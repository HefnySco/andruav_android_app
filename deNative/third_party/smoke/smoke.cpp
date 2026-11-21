#include <openssl/ssl.h>
#include <curl/curl.h>
#include <boost/beast/websocket.hpp>

#include <opencv2/objdetect/aruco_detector.hpp>
#include <opencv2/tracking.hpp>
#include <onnxruntime_cxx_api.h>

extern "C" int de_deps_smoke_version()
{
    return OPENSSL_VERSION_NUMBER + LIBCURL_VERSION_NUM;
}

// AN-0198: force the ArUco detector, KCF tracker and Ort::Session symbols
// into the link so a missing library or a stale ABI fails here, not in a
// module build. Never runs on device - link-time proof only.
extern "C" int de_deps_smoke_cv()
{
    cv::aruco::ArucoDetector detector(
        cv::aruco::getPredefinedDictionary(cv::aruco::DICT_5X5_100),
        cv::aruco::DetectorParameters());
    cv::Ptr<cv::Tracker> tracker = cv::TrackerKCF::create();
    (void)detector;
    return tracker.empty() ? 0 : 1;
}

extern "C" Ort::Session* de_deps_smoke_ort(const char* model_path)
{
    static Ort::Env env(ORT_LOGGING_LEVEL_WARNING, "de_deps_smoke");
    Ort::SessionOptions options;
    return new Ort::Session(env, model_path, options);
}
