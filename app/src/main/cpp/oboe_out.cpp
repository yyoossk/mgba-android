/*
 * mGBA for Android - Oboe での音声出力（第25弾）
 *   Oboe は Google の音声ライブラリ。古い端末（Android 8.0・8.1）では AAudio に不具合が多いので、
 *   Oboe が OpenSL ES に切り替えたり、端末ごとの不具合をよけたりしてくれる。
 *   設定「音声出力の方式」で選ぶ（自動 = Android 8.1 以前は Oboe、それより新しい端末は AAudio を直接使う）。
 *   mgba_jni.c からは C の関数として呼ぶ。
 */
#include <cstring>
#include <oboe/Oboe.h>
#include <memory>
#include <mutex>

extern "C" void mgbaOboeData(void* data, int frames, int isFloat);
extern "C" void mgbaOboeDisconnected(void);

namespace {

class Callback : public oboe::AudioStreamDataCallback, public oboe::AudioStreamErrorCallback {
public:
	oboe::DataCallbackResult onAudioReady(oboe::AudioStream* s, void* data, int32_t frames) override {
		mgbaOboeData(data, frames, s->getFormat() == oboe::AudioFormat::Float ? 1 : 0);
		return oboe::DataCallbackResult::Continue;
	}
	void onErrorAfterClose(oboe::AudioStream* s, oboe::Result error) override {
		(void) s;
		if (error == oboe::Result::ErrorDisconnected) {
			mgbaOboeDisconnected(); /* イヤホンを抜いた等：開き直してもらう */
		}
	}
};

Callback gCallback;
std::shared_ptr<oboe::AudioStream> gStream;
std::mutex gLock;

int gPowerSave = 0, gDeviceId = 0, gUsageMedia = 0;

bool tryOpen(int rate, bool useFloat, oboe::SharingMode sharing) {
	oboe::AudioStreamBuilder b;
	b.setDirection(oboe::Direction::Output)
		->setPerformanceMode(gPowerSave ? oboe::PerformanceMode::PowerSaving : oboe::PerformanceMode::LowLatency)
		->setSharingMode(sharing)
		->setFormat(useFloat ? oboe::AudioFormat::Float : oboe::AudioFormat::I16)
		->setChannelCount(oboe::ChannelCount::Stereo)
		->setSampleRate(rate)
		->setSampleRateConversionQuality(oboe::SampleRateConversionQuality::Medium)
		->setFormatConversionAllowed(true)
		->setChannelConversionAllowed(true)
		->setUsage(gUsageMedia ? oboe::Usage::Media : oboe::Usage::Game)
		->setContentType(oboe::ContentType::Music)
		->setDataCallback(&gCallback)
		->setErrorCallback(&gCallback);
	if (gDeviceId > 0) b.setDeviceId(gDeviceId);
	return b.openStream(gStream) == oboe::Result::OK && gStream;
}

} // namespace

extern "C" {

/* 開き方の設定（省電力・出力先の固定・メディアの音として出す） */
void oboeOutOptions(int powerSave, int deviceId, int usageMedia) {
	gPowerSave = powerSave;
	gDeviceId = deviceId;
	gUsageMedia = usageMedia;
}

/* 開く。1 = 開けた（独占モードを先に試す） */
int oboeOutOpen(int rate, int useFloat) {
	std::lock_guard<std::mutex> g(gLock);
	if (gStream) {
		gStream->close();
		gStream.reset();
	}
	// v1.15.1：RetroArch と同じく共有モードを先に（独占モードは端末によって音が途切れることがある）
	if (tryOpen(rate, useFloat != 0, oboe::SharingMode::Shared)) return 1;
	gStream.reset();
	if (tryOpen(rate, useFloat != 0, oboe::SharingMode::Exclusive)) return 1;
	gStream.reset();
	return 0;
}

void oboeOutClose(void) {
	std::lock_guard<std::mutex> g(gLock);
	if (gStream) {
		gStream->stop();
		gStream->close();
		gStream.reset();
	}
}

int oboeOutIsOpen(void) {
	std::lock_guard<std::mutex> g(gLock);
	return gStream ? 1 : 0;
}

int oboeOutIsFloat(void) {
	std::lock_guard<std::mutex> g(gLock);
	return gStream && gStream->getFormat() == oboe::AudioFormat::Float ? 1 : 0;
}

int oboeOutExclusive(void) {
	std::lock_guard<std::mutex> g(gLock);
	return gStream && gStream->getSharingMode() == oboe::SharingMode::Exclusive ? 1 : 0;
}

int oboeOutRate(void) {
	std::lock_guard<std::mutex> g(gLock);
	return gStream ? gStream->getSampleRate() : 0;
}

int oboeOutBurst(void) {
	std::lock_guard<std::mutex> g(gLock);
	return gStream ? gStream->getFramesPerBurst() : 0;
}

/* OpenSL ES のときは 1（遅延が少し長い出し方） */
int oboeOutIsOpenSL(void) {
	std::lock_guard<std::mutex> g(gLock);
	return gStream && gStream->getAudioApi() == oboe::AudioApi::OpenSLES ? 1 : 0;
}

void oboeOutStart(void) {
	std::lock_guard<std::mutex> g(gLock);
	if (gStream) gStream->requestStart();
}

void oboeOutPause(void) {
	std::lock_guard<std::mutex> g(gLock);
	if (gStream) gStream->requestPause();
}

int oboeOutRunning(void) {
	std::lock_guard<std::mutex> g(gLock);
	if (!gStream) return 0;
	auto st = gStream->getState();
	return st == oboe::StreamState::Started || st == oboe::StreamState::Starting ? 1 : 0;
}

int oboeOutBufferSize(void) {
	std::lock_guard<std::mutex> g(gLock);
	return gStream ? gStream->getBufferSizeInFrames() : 0;
}

int oboeOutSetBufferSize(int frames) {
	std::lock_guard<std::mutex> g(gLock);
	if (!gStream) return 0;
	auto r = gStream->setBufferSizeInFrames(frames);
	return r ? r.value() : gStream->getBufferSizeInFrames();
}

/* 出力が間に合わなかった回数（分からない方式では -1） */
int oboeOutXruns(void) {
	std::lock_guard<std::mutex> g(gLock);
	if (!gStream || !gStream->isXRunCountSupported()) return -1;
	auto r = gStream->getXRunCount();
	return r ? r.value() : -1;
}

}
