/**
 * @file de_framebus.cpp
 * @brief Frame-bus producer (AN-0197). JNI bridge for
 *        ap.andruav_ap.denative.framebus.FrameBusProducer.
 *
 * Implements the wire layout of droneengage_common
 * frame_bus.hpp @ a802d06 - the structs below mirror that
 * header field for field (the file now lives in de_framebus/;
 * the layout is re-declared here so libde_framebus stays
 * self-contained - do not diverge). One producer owns a memfd ring of
 * raw frames, serves consumers on a Unix socket (FrameBusHello then the
 * ring fd over SCM_RIGHTS) and writes frames Java hands it.
 *
 * Differences from the Linux reference producer: up to
 * kMaxClients consumers are served at once (perceive + precland share
 * the stream) and a consumer may write an ASCII request line on the
 * socket after the handshake ("profile=landing\n") - Java polls it out
 * with nativePollRequest and applies it to the capture request.
 */

#include <jni.h>
#include <android/log.h>

#include <atomic>
#include <cerrno>
#include <cstdint>
#include <cstring>
#include <ctime>
#include <deque>
#include <mutex>
#include <set>
#include <string>
#include <thread>
#include <vector>

#include <fcntl.h>
#include <sys/mman.h>
#include <sys/select.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <linux/futex.h>
#include <climits>
#include <sys/un.h>
#include <unistd.h>

namespace {

constexpr char kLogTag[] = "de_framebus";

// Bionic declares memfd_create() only for API >= 30 while the kernel has
// had it since Android 3.17 - call the syscall directly (same thing the
// de_common reference does on Linux).
#ifndef MFD_CLOEXEC
#define MFD_CLOEXEC 0x0001U
#endif

int memfdCreate(const char* name)
{
#ifdef SYS_memfd_create
    return static_cast<int>(::syscall(SYS_memfd_create, name, MFD_CLOEXEC));
#else
    errno = ENOSYS;
    return -1;
#endif
}

// ---- mirrored wire layout (de_common frame_bus.hpp @ a802d06, now de_framebus/) ----

constexpr uint32_t kMagic        = 0x31424644;  // "DFB1" LE
constexpr uint32_t kVersion      = 1;
constexpr size_t   kPayloadAlign = 64;
constexpr int      kMaxClients   = 8;

struct FrameBusHello
{
    uint32_t magic;
    uint32_t version;
    uint32_t slot_count;
    uint32_t slot_bytes;
    uint32_t ring_header_bytes;
    uint32_t reserved;
    uint64_t shm_bytes;
};
static_assert(sizeof(FrameBusHello) == 32, "hello must stay 32 bytes");

struct FrameBusRingHeader
{
    uint32_t magic;
    uint32_t version;
    uint32_t slot_count;
    uint32_t slot_bytes;
    std::atomic<uint64_t> write_seq;
    uint64_t reserved[5];
};

struct FrameBusSlotHeader
{
    uint64_t seq;
    uint64_t tm_capture;   // CLOCK_MONOTONIC us
    uint32_t width;
    uint32_t height;
    uint32_t format;
    uint32_t stride;
    uint32_t payload_len;
    uint32_t flags;
    uint64_t seq_end;      // seqlock
};
static_assert(sizeof(FrameBusSlotHeader) == 48, "slot header must stay 48 bytes");

uint64_t monotonicNowUsec()
{
    struct timespec ts {};
    ::clock_gettime(CLOCK_MONOTONIC, &ts);
    return static_cast<uint64_t>(ts.tv_sec) * 1000000ULL
         + static_cast<uint64_t>(ts.tv_nsec) / 1000ULL;
}

// -------------------------------------------------------------------------

class Producer
{
public:
    ~Producer() { stop(); }

    bool start(const std::string& socket_path, uint32_t slot_count,
               uint32_t max_payload_bytes)
    {
        stop();
        m_socket_path = socket_path;
        m_slot_count  = slot_count;
        m_capacity    = ((max_payload_bytes + kPayloadAlign - 1)
                         / kPayloadAlign) * kPayloadAlign;
        m_slot_bytes  = sizeof(FrameBusSlotHeader) + m_capacity;
        m_shm_bytes   = sizeof(FrameBusRingHeader)
                      + static_cast<size_t>(slot_count) * m_slot_bytes;

        m_shm_fd = memfdCreate("de_frame_bus");
        if (m_shm_fd < 0)
        {
            __android_log_print(ANDROID_LOG_ERROR, kLogTag,
                                "memfd_create failed: %s", strerror(errno));
            return false;
        }
        if (::ftruncate(m_shm_fd, static_cast<off_t>(m_shm_bytes)) != 0)
        {
            __android_log_print(ANDROID_LOG_ERROR, kLogTag,
                                "ftruncate failed: %s", strerror(errno));
            stop();
            return false;
        }
        m_map = ::mmap(nullptr, m_shm_bytes, PROT_READ | PROT_WRITE,
                       MAP_SHARED, m_shm_fd, 0);
        if (m_map == MAP_FAILED)
        {
            m_map = nullptr;
            __android_log_print(ANDROID_LOG_ERROR, kLogTag,
                                "mmap failed: %s", strerror(errno));
            stop();
            return false;
        }
        std::memset(m_map, 0, m_shm_bytes);

        auto* ring = reinterpret_cast<FrameBusRingHeader*>(m_map);
        ring->magic      = kMagic;
        ring->version    = kVersion;
        ring->slot_count = slot_count;
        ring->slot_bytes = m_slot_bytes;
        ring->write_seq.store(0, std::memory_order_relaxed);

        ::unlink(m_socket_path.c_str());
        m_listen_fd = ::socket(AF_UNIX, SOCK_STREAM, 0);
        if (m_listen_fd < 0)
        {
            __android_log_print(ANDROID_LOG_ERROR, kLogTag,
                                "socket() failed: %s", strerror(errno));
            stop();
            return false;
        }
        struct sockaddr_un addr {};
        addr.sun_family = AF_UNIX;
        if (m_socket_path.size() >= sizeof(addr.sun_path))
        {
            __android_log_print(ANDROID_LOG_ERROR, kLogTag,
                                "socket path too long: %s", m_socket_path.c_str());
            stop();
            return false;
        }
        std::strncpy(addr.sun_path, m_socket_path.c_str(), sizeof(addr.sun_path) - 1);
        if (::bind(m_listen_fd, reinterpret_cast<struct sockaddr*>(&addr),
                   sizeof(addr)) != 0 ||
            ::listen(m_listen_fd, kMaxClients) != 0)
        {
            __android_log_print(ANDROID_LOG_ERROR, kLogTag,
                                "bind/listen %s failed: %s",
                                m_socket_path.c_str(), strerror(errno));
            stop();
            return false;
        }
        // Same-uid module processes connect; keep the node owner-only.
        ::chmod(m_socket_path.c_str(), 0600);

        m_run = true;
        m_thread = std::thread(&Producer::run, this);
        __android_log_print(ANDROID_LOG_INFO, kLogTag,
                            "frame bus on %s (%u slots x %u payload)",
                            m_socket_path.c_str(), slot_count, m_capacity);
        return true;
    }

    void stop()
    {
        m_run = false;
        if (m_listen_fd >= 0)
        {
            ::shutdown(m_listen_fd, SHUT_RDWR);
            // poke the accept loop so the thread can exit promptly
            const int poke = ::socket(AF_UNIX, SOCK_STREAM, 0);
            if (poke >= 0)
            {
                struct sockaddr_un addr {};
                addr.sun_family = AF_UNIX;
                std::strncpy(addr.sun_path, m_socket_path.c_str(),
                             sizeof(addr.sun_path) - 1);
                ::connect(poke, reinterpret_cast<struct sockaddr*>(&addr),
                          sizeof(addr));
                ::close(poke);
            }
        }
        if (m_thread.joinable()) m_thread.join();
        for (const Client& client : m_clients)
        {
            ::close(client.fd);
        }
        m_clients.clear();
        if (m_listen_fd >= 0) { ::close(m_listen_fd); m_listen_fd = -1; }
        if (m_map != nullptr) { ::munmap(m_map, m_shm_bytes); m_map = nullptr; }
        if (m_shm_fd >= 0)    { ::close(m_shm_fd);   m_shm_fd   = -1; }
        if (!m_socket_path.empty()) ::unlink(m_socket_path.c_str());
    }

    /**
     * Write one frame into slot (seq % slot_count). Same commit order as
     * the Linux reference: payload, fields, seq_end, then write_seq
     * (release). Returns false when the payload exceeds the ring
     * capacity - the frame is skipped, seq still advances so consumers
     * see the drop.
     */
    bool writeFrame(const uint8_t* data, uint32_t len, uint32_t width,
                    uint32_t height, uint32_t format, uint32_t stride,
                    uint64_t tm_capture)
    {
        if (m_map == nullptr) return false;
        const uint64_t seq = m_seq.fetch_add(1, std::memory_order_relaxed) + 1;

        auto* ring = reinterpret_cast<FrameBusRingHeader*>(m_map);
        const uint32_t index = static_cast<uint32_t>(seq % ring->slot_count);
        auto* slot = reinterpret_cast<FrameBusSlotHeader*>(
            static_cast<uint8_t*>(m_map) + sizeof(FrameBusRingHeader)
            + static_cast<size_t>(index) * ring->slot_bytes);
        uint8_t* payload = reinterpret_cast<uint8_t*>(slot)
                         + sizeof(FrameBusSlotHeader);

        uint32_t payload_len = len;
        if (len > m_capacity)
        {
            // over-capacity frame: commit an empty slot so the seq gap
            // is visible instead of a torn payload
            payload_len = 0;
        }
        else
        {
            std::memcpy(payload, data, len);
        }

        slot->seq         = seq;
        slot->tm_capture  = tm_capture != 0 ? tm_capture : monotonicNowUsec();
        slot->width       = width;
        slot->height      = height;
        slot->format      = format;
        slot->stride      = stride;
        slot->payload_len = payload_len;
        slot->flags       = 0;
        std::atomic_thread_fence(std::memory_order_release);
        slot->seq_end     = seq;
        std::atomic_thread_fence(std::memory_order_release);
        ring->write_seq.store(seq, std::memory_order_release);
        // AN-0260: wake every reader sleeping on the low 32 bits of
        // write_seq (de_common CA-0051 waitNext, FUTEX_WAIT). Without it a
        // reader sleeps its whole read timeout - de_tracker got 2 fps.
        // The plain (non-private) op: the readers live in other processes.
        ::syscall(SYS_futex, reinterpret_cast<uint32_t*>(&ring->write_seq),
                  FUTEX_WAKE, static_cast<uint32_t>(INT_MAX), nullptr, nullptr, 0);
        return payload_len == len;
    }

    int clientCount() const
    {
        return static_cast<int>(m_clients.size());
    }

    /** Pop one pending consumer request line, or "" when none. */
    std::string pollRequest()
    {
        std::lock_guard<std::mutex> lock(m_requests_lock);
        if (m_requests.empty()) return std::string();
        std::string out = m_requests.front();
        m_requests.pop_front();
        return out;
    }

private:
    struct Client
    {
        int         fd = -1;
        std::string line;
    };

    void run()
    {
        while (m_run)
        {
            fd_set read_set;
            FD_ZERO(&read_set);
            int max_fd = -1;
            if (m_listen_fd >= 0 &&
                static_cast<int>(m_clients.size()) < kMaxClients)
            {
                FD_SET(m_listen_fd, &read_set);
                max_fd = m_listen_fd;
            }
            for (const Client& client : m_clients)
            {
                FD_SET(client.fd, &read_set);
                if (client.fd > max_fd) max_fd = client.fd;
            }
            struct timeval tv { 0, 100000 };   // 100 ms tick keeps stop() snappy
            const int ready = ::select(max_fd + 1, &read_set,
                                       nullptr, nullptr, &tv);
            if (ready < 0)
            {
                if (errno == EINTR) continue;
                break;
            }
            if (!m_run) break;
            if (ready == 0) continue;

            if (m_listen_fd >= 0 && FD_ISSET(m_listen_fd, &read_set))
            {
                acceptClient();
            }
            pollClients(read_set);
        }
    }

    /** hello + SCM_RIGHTS fd handoff, same order as the Linux reference. */
    void acceptClient()
    {
        const int client = ::accept(m_listen_fd, nullptr, nullptr);
        if (client < 0) return;

        FrameBusHello hello {};
        hello.magic             = kMagic;
        hello.version           = kVersion;
        hello.slot_count        = m_slot_count;
        hello.slot_bytes        = m_slot_bytes;
        hello.ring_header_bytes = sizeof(FrameBusRingHeader);
        hello.shm_bytes         = m_shm_bytes;
        if (::send(client, &hello, sizeof(hello), MSG_NOSIGNAL) !=
            static_cast<ssize_t>(sizeof(hello)))
        {
            ::close(client);
            return;
        }

        char data = 'F';
        struct iovec iov { &data, 1 };
        char control[CMSG_SPACE(sizeof(int))] {};
        struct msghdr msg {};
        msg.msg_iov        = &iov;
        msg.msg_iovlen     = 1;
        msg.msg_control    = control;
        msg.msg_controllen = sizeof(control);
        struct cmsghdr* cmsg = CMSG_FIRSTHDR(&msg);
        cmsg->cmsg_level = SOL_SOCKET;
        cmsg->cmsg_type  = SCM_RIGHTS;
        cmsg->cmsg_len   = CMSG_LEN(sizeof(int));
        std::memcpy(CMSG_DATA(cmsg), &m_shm_fd, sizeof(int));
        msg.msg_controllen = cmsg->cmsg_len;

        if (::sendmsg(client, &msg, MSG_NOSIGNAL) < 0)
        {
            ::close(client);
            return;
        }
        m_clients.push_back(Client { client, std::string() });
        __android_log_print(ANDROID_LOG_INFO, kLogTag,
                            "consumer connected (%zu)", m_clients.size());
    }

    /**
     * Drop dead clients (EOF or error), drain request bytes from live
     * ones. A completed line goes to the Java-visible request queue.
     */
    void pollClients(const fd_set& read_set)
    {
        char buffer[256];
        for (size_t i = 0; i < m_clients.size();)
        {
            Client& client = m_clients[i];
            if (!FD_ISSET(client.fd, &read_set))
            {
                ++i;
                continue;
            }
            const ssize_t n = ::recv(client.fd, buffer, sizeof(buffer), 0);
            if (n <= 0)
            {
                // EOF or error: consumer is gone
                __android_log_print(ANDROID_LOG_INFO, kLogTag,
                                    "consumer disconnected");
                ::close(client.fd);
                m_clients.erase(m_clients.begin() + i);
                continue;
            }
            for (ssize_t j = 0; j < n; ++j)
            {
                const char c = buffer[j];
                if (c == '\n')
                {
                    pushRequest(client.line);
                    client.line.clear();
                }
                else if (c != '\r' && client.line.size() < 240)
                {
                    client.line.push_back(c);
                }
            }
            ++i;
        }
    }

    void pushRequest(const std::string& line)
    {
        if (line.empty()) return;
        std::lock_guard<std::mutex> lock(m_requests_lock);
        if (m_requests.size() >= 8) m_requests.pop_front();
        m_requests.push_back(line);
    }

    std::string          m_socket_path;
    int                  m_shm_fd    = -1;
    int                  m_listen_fd = -1;
    void*                m_map       = nullptr;
    uint32_t             m_slot_count = 0;
    uint32_t             m_capacity   = 0;
    uint32_t             m_slot_bytes = 0;
    size_t               m_shm_bytes  = 0;
    std::vector<Client>  m_clients;
    std::deque<std::string> m_requests;
    std::mutex           m_requests_lock;
    std::atomic<bool>    m_run { false };
    std::atomic<uint64_t> m_seq { 0 };
    std::thread          m_thread;
};

// Live-producer registry so a stale handle cannot dangle into freed memory.
std::mutex         g_producers_lock;
std::set<Producer*> g_producers;

Producer* lookup(jlong handle)
{
    std::lock_guard<std::mutex> lock(g_producers_lock);
    Producer* producer = reinterpret_cast<Producer*>(handle);
    return g_producers.count(producer) ? producer : nullptr;
}

} // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_ap_andruav_1ap_denative_framebus_FrameBusProducer_nativeStart(
        JNIEnv* env, jclass /* clazz */,
        jstring jsocket_path, jint slot_count, jint max_payload_bytes)
{
    const char* socket_path = env->GetStringUTFChars(jsocket_path, nullptr);
    if (socket_path == nullptr) return 0;
    auto* producer = new Producer();
    const bool ok = producer->start(socket_path,
                                    static_cast<uint32_t>(slot_count),
                                    static_cast<uint32_t>(max_payload_bytes));
    env->ReleaseStringUTFChars(jsocket_path, socket_path);
    if (!ok)
    {
        delete producer;
        return 0;
    }
    std::lock_guard<std::mutex> lock(g_producers_lock);
    g_producers.insert(producer);
    return reinterpret_cast<jlong>(producer);
}

extern "C" JNIEXPORT jint JNICALL
Java_ap_andruav_1ap_denative_framebus_FrameBusProducer_nativeWriteFrame(
        JNIEnv* env, jclass /* clazz */,
        jlong handle, jbyteArray jdata, jint len,
        jint width, jint height, jint format, jint stride, jlong tm_capture)
{
    Producer* producer = lookup(handle);
    if (producer == nullptr || jdata == nullptr || len <= 0) return 0;
    jbyte* bytes = env->GetByteArrayElements(jdata, nullptr);
    if (bytes == nullptr) return 0;
    const bool ok = producer->writeFrame(
        reinterpret_cast<const uint8_t*>(bytes),
        static_cast<uint32_t>(len),
        static_cast<uint32_t>(width),
        static_cast<uint32_t>(height),
        static_cast<uint32_t>(format),
        static_cast<uint32_t>(stride),
        static_cast<uint64_t>(tm_capture));
    env->ReleaseByteArrayElements(jdata, bytes, JNI_ABORT);
    return ok ? 1 : 0;
}

extern "C" JNIEXPORT jstring JNICALL
Java_ap_andruav_1ap_denative_framebus_FrameBusProducer_nativePollRequest(
        JNIEnv* env, jclass /* clazz */, jlong handle)
{
    Producer* producer = lookup(handle);
    if (producer == nullptr) return nullptr;
    const std::string request = producer->pollRequest();
    if (request.empty()) return nullptr;
    return env->NewStringUTF(request.c_str());
}

extern "C" JNIEXPORT jint JNICALL
Java_ap_andruav_1ap_denative_framebus_FrameBusProducer_nativeClientCount(
        JNIEnv* /* env */, jclass /* clazz */, jlong handle)
{
    Producer* producer = lookup(handle);
    return producer != nullptr ? producer->clientCount() : 0;
}

extern "C" JNIEXPORT void JNICALL
Java_ap_andruav_1ap_denative_framebus_FrameBusProducer_nativeStop(
        JNIEnv* /* env */, jclass /* clazz */, jlong handle)
{
    Producer* producer = lookup(handle);
    if (producer == nullptr) return;
    {
        std::lock_guard<std::mutex> lock(g_producers_lock);
        g_producers.erase(producer);
    }
    delete producer;
}
