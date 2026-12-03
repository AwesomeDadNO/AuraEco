#import <Foundation/Foundation.h>
#import <MediaPlayer/MediaPlayer.h>

static void (*receiver)(int);
static NSMutableArray *handlers;

static void addCommand(MPRemoteCommand *command, int number) {
    command.enabled = NO;
    [handlers addObject:@[command, [command addTargetWithHandler:^MPRemoteCommandHandlerStatus(MPRemoteCommandEvent *event) {
        if (receiver == NULL) return MPRemoteCommandHandlerStatusCommandFailed;
        receiver(number);
        return MPRemoteCommandHandlerStatusSuccess;
    }]]];
}

void aura_media_start(void (*callback)(int)) {
    dispatch_async(dispatch_get_main_queue(), ^{
        receiver = callback;
        if (handlers != nil) return;
        handlers = [NSMutableArray array];
        MPRemoteCommandCenter *center = [MPRemoteCommandCenter sharedCommandCenter];
        addCommand(center.togglePlayPauseCommand, 1);
        addCommand(center.nextTrackCommand, 2);
        addCommand(center.previousTrackCommand, 3);
        addCommand(center.playCommand, 4);
        addCommand(center.pauseCommand, 5);
    });
}

void aura_media_state(const char *title, const char *artist, double duration, double position, int playing) {
    NSString *track = title ? [NSString stringWithUTF8String:title] : @"";
    NSString *performer = artist ? [NSString stringWithUTF8String:artist] : @"";
    dispatch_async(dispatch_get_main_queue(), ^{
        MPNowPlayingInfoCenter *center = [MPNowPlayingInfoCenter defaultCenter];
        for (NSArray *entry in handlers) {
            MPRemoteCommand *command = entry[0];
            command.enabled = track.length > 0;
        }
        if (track.length == 0) {
            center.nowPlayingInfo = nil;
            center.playbackState = MPNowPlayingPlaybackStateStopped;
        } else {
            center.nowPlayingInfo = @{
                MPMediaItemPropertyTitle: track,
                MPMediaItemPropertyArtist: performer ?: @"",
                MPMediaItemPropertyPlaybackDuration: @(duration),
                MPNowPlayingInfoPropertyElapsedPlaybackTime: @(position),
                MPNowPlayingInfoPropertyPlaybackRate: @(playing ? 1.0 : 0.0)
            };
            center.playbackState = playing ? MPNowPlayingPlaybackStatePlaying : MPNowPlayingPlaybackStatePaused;
        }
    });
}

void aura_media_stop(void) {
    dispatch_async(dispatch_get_main_queue(), ^{
        receiver = NULL;
        for (NSArray *entry in handlers) [entry[0] removeTarget:entry[1]];
        handlers = nil;
        MPNowPlayingInfoCenter *center = [MPNowPlayingInfoCenter defaultCenter];
        center.nowPlayingInfo = nil;
        center.playbackState = MPNowPlayingPlaybackStateStopped;
    });
}
