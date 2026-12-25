import Foundation
import AVFoundation
import MediaPlayer
import MusifyShared

final class AVFoundationPlaybackEngine: NSObject, NativeIosAudioDriver {
    private var player: AVPlayer?
    private var timeObserver: Any?
    private var statusObservation: NSKeyValueObservation?
    private var endObserver: NSObjectProtocol?
    private var interruptionObserver: NSObjectProtocol?
    weak var bridge: IosPlaybackEngine?

    override init() {
        super.init()
        configureAudioSession()
        configureRemoteCommands()
        observeInterruptions()
    }

    private func configureAudioSession() {
        let session = AVAudioSession.sharedInstance()
        do {
            try session.setCategory(.playback, mode: .default, options: [])
            try session.setActive(true)
        } catch {
            print("MUSIFY AVAudioSession error: \(error.localizedDescription)")
        }
    }

    private func observeInterruptions() {
        interruptionObserver = NotificationCenter.default.addObserver(
            forName: AVAudioSession.interruptionNotification,
            object: nil,
            queue: .main
        ) { [weak self] notification in
            guard let info = notification.userInfo,
                  let typeRaw = info[AVAudioSessionInterruptionTypeKey] as? UInt,
                  let type = AVAudioSession.InterruptionType(rawValue: typeRaw) else { return }
            if type == .began {
                self?.pause()
            } else if type == .ended,
                      let optsRaw = info[AVAudioSessionInterruptionOptionKey] as? UInt,
                      AVAudioSession.InterruptionOptions(rawValue: optsRaw).contains(.shouldResume) {
                self?.play()
            }
        }
    }

    private func configureRemoteCommands() {
        let center = MPRemoteCommandCenter.shared()
        center.playCommand.addTarget { [weak self] _ in
            self?.play()
            return .success
        }
        center.pauseCommand.addTarget { [weak self] _ in
            self?.pause()
            return .success
        }
        center.changePlaybackPositionCommand.addTarget { [weak self] event in
            guard let posEvent = event as? MPChangePlaybackPositionCommandEvent else { return .commandFailed }
            self?.seekTo(positionMs: Int64(posEvent.positionTime * 1000))
            return .success
        }
    }

    func loadAndPlay(
        streamUrl: String,
        title: String,
        artist: String,
        album: String?,
        artworkUrl: String?,
        startPositionMs: Int64,
        autoPlay: Bool
    ) {
        cleanupCurrentItem()
        guard let url = URL(string: streamUrl) else {
            bridge?.onNativePlaybackUpdate(
                isPlaying: false,
                isBuffering: false,
                positionMs: 0,
                durationMs: 0,
                didFinishTrack: false,
                errorMessage: "Invalid audio stream URL."
            )
            return
        }

        let item = AVPlayerItem(url: url)
        let avPlayer = player ?? AVPlayer()
        self.player = avPlayer
        avPlayer.replaceCurrentItem(with: item)

        statusObservation = item.observe(\.status, options: [.new]) { [weak self] observedItem, _ in
            DispatchQueue.main.async {
                if observedItem.status == .failed {
                    self?.bridge?.onNativePlaybackUpdate(
                        isPlaying: false,
                        isBuffering: false,
                        positionMs: 0,
                        durationMs: 0,
                        didFinishTrack: false,
                        errorMessage: observedItem.error?.localizedDescription ?? "Stream failed."
                    )
                }
            }
        }

        endObserver = NotificationCenter.default.addObserver(
            forName: .AVPlayerItemDidPlayToEndTime,
            object: item,
            queue: .main
        ) { [weak self] _ in
            self?.bridge?.onNativePlaybackUpdate(
                isPlaying: false,
                isBuffering: false,
                positionMs: 0,
                durationMs: 0,
                didFinishTrack: true,
                errorMessage: nil
            )
        }

        let interval = CMTime(seconds: 0.4, preferredTimescale: 600)
        timeObserver = avPlayer.addPeriodicTimeObserver(forInterval: interval, queue: .main) { [weak self] time in
            guard let self = self, let currentItem = avPlayer.currentItem else { return }
            let posMs = Int64(max(0, CMTimeGetSeconds(time) * 1000))
            let durSeconds = CMTimeGetSeconds(currentItem.duration)
            let durMs = durSeconds.isFinite ? Int64(max(0, durSeconds * 1000)) : 0
            let isPlaying = avPlayer.timeControlStatus == .playing
            let isBuffering = avPlayer.timeControlStatus == .waitingToPlayAtSpecifiedRate
            self.bridge?.onNativePlaybackUpdate(
                isPlaying: isPlaying,
                isBuffering: isBuffering,
                positionMs: posMs,
                durationMs: durMs,
                didFinishTrack: false,
                errorMessage: nil
            )
            self.updateNowPlayingInfo(title: title, artist: artist, album: album, durationSec: durSeconds, elapsedSec: CMTimeGetSeconds(time), rate: isPlaying ? 1.0 : 0.0)
        }

        if startPositionMs > 0 {
            let cm = CMTime(seconds: Double(startPositionMs) / 1000.0, preferredTimescale: 600)
            avPlayer.seek(to: cm)
        }
        if autoPlay {
            avPlayer.play()
        }
    }

    func play() {
        player?.play()
    }

    func pause() {
        player?.pause()
    }

    func seekTo(positionMs: Int64) {
        let cm = CMTime(seconds: Double(positionMs) / 1000.0, preferredTimescale: 600)
        player?.seek(to: cm)
    }

    func setVolume(volume: Float) {
        player?.volume = volume
    }

    private func updateNowPlayingInfo(title: String, artist: String, album: String?, durationSec: Double, elapsedSec: Double, rate: Double) {
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: title,
            MPMediaItemPropertyArtist: artist,
            MPNowPlayingInfoPropertyPlaybackRate: rate,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: elapsedSec.isFinite ? elapsedSec : 0
        ]
        if let album = album { info[MPMediaItemPropertyAlbumTitle] = album }
        if durationSec.isFinite && durationSec > 0 { info[MPMediaItemPropertyPlaybackDuration] = durationSec }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = info
    }

    private func cleanupCurrentItem() {
        if let obs = timeObserver {
            player?.removeTimeObserver(obs)
            timeObserver = nil
        }
        statusObservation?.invalidate()
        statusObservation = nil
        if let endObs = endObserver {
            NotificationCenter.default.removeObserver(endObs)
            endObserver = nil
        }
    }
}
