package com.aura.amp;

import android.app.PendingIntent;
import android.content.Intent;
import android.net.Uri;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import java.io.File;
import java.io.FileOutputStream;
import java.net.URL;
import java.net.HttpURLConnection;
import java.io.InputStream;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import androidx.annotation.Nullable;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.Player;
import androidx.media3.common.ForwardingPlayer;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.MediaLibraryService;
import androidx.media3.session.LibraryResult;
import androidx.media3.session.MediaLibraryService.MediaLibrarySession;
import androidx.media3.session.MediaSession;
import com.aura.amp.data.DownloadManager;
import com.aura.amp.data.ListeningStatsManager;
import com.aura.amp.data.LocalAudioManager;
import com.aura.amp.data.AndroidAutoSourceLoader;
import com.aura.amp.data.PlaylistManager;
import com.aura.amp.data.UserPreferences;
import com.aura.amp.player.AudioPlayerManager;
import com.aura.amp.ui.model.Track;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.SettableFuture;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Single playback authority shared by Android system controls, Web UI and home widget. */
@androidx.annotation.OptIn(markerClass = UnstableApi.class)
public final class AuraMediaService extends MediaLibraryService {
    private MediaLibrarySession session;
    private ExoPlayer player;
    private Player sessionPlayer;
    private final Handler playbackStatsHandler=new Handler(Looper.getMainLooper());
    private long lastPlaybackStatsTickMs=0L;
    private volatile String artworkLast="";
    private final Map<String,List<MediaItem>> sourceChildren=new ConcurrentHashMap<>();
    private final Map<String,Track> sourceTracks=new ConcurrentHashMap<>();

    private volatile String lastCarBrowseParent=""; // AURA_AMP_QUEUE_CAST_FIX_20261106
    private static final String CAR_ROOT="aura:root";
    private static final String CAR_OFFLINE="aura:offline";
    private static final String CAR_COLLECTIONS="aura:collections";
    private static final String CAR_LOCAL="aura:local";
    private static final String CAR_LOCAL_PREFIX="aura:local:";
    private static final String CAR_PLAYLISTS="aura:playlists";
    private static final String CAR_PLAYLIST_PREFIX="aura:playlist:";
    private static final String CAR_SOURCE_FOLDER_PREFIX="aura:source-folder:";
    private static final String CAR_SOURCE_PREFIX="aura:source:";
    private static final String CAR_COLLECTION_PREFIX="aura:collection:";
    private static final String CAR_OFFLINE_PREFIX="aura:track:";

    private final Runnable playbackStatsTicker=new Runnable(){
        @Override public void run(){
            if(player==null||!player.isPlaying()){lastPlaybackStatsTickMs=0L;return;}
            long now=SystemClock.elapsedRealtime();
            if(lastPlaybackStatsTickMs>0L){
                ListeningStatsManager.INSTANCE.recordPlaybackMillis(AuraMediaService.this,now-lastPlaybackStatsTickMs);
            }
            lastPlaybackStatsTickMs=now;
            playbackStatsHandler.postDelayed(this,15000L);
        }
    };

    private final Runnable widgetProgressTicker=new Runnable(){
        @Override public void run(){
            if(player==null||!player.isPlaying())return;
            if(AuraWidgetEngine.hasAnyWidgets(AuraMediaService.this)){
                long pos=Math.max(0L,player.getCurrentPosition());
                long dur=player.getDuration()>0L?player.getDuration():0L;
                AuraWidgetEngine.syncProgress(AuraMediaService.this,pos,dur,true);
            }
            playbackStatsHandler.postDelayed(this,1000L);
        }
    };

    private void setWidgetProgressActive(boolean active){
        playbackStatsHandler.removeCallbacks(widgetProgressTicker);
        if(active){
            playbackStatsHandler.postDelayed(widgetProgressTicker,1000L);
        }
    }

    private void setPlaybackStatsActive(boolean active){
        playbackStatsHandler.removeCallbacks(playbackStatsTicker);
        lastPlaybackStatsTickMs=0L;
        if(active){
            lastPlaybackStatsTickMs=SystemClock.elapsedRealtime();
            playbackStatsHandler.postDelayed(playbackStatsTicker,15000L);
        }
    }

    /** Bridge system/Android Auto skip buttons to AuraAmp's app-managed stream queue. */
    private final class AuraSessionPlayer extends ForwardingPlayer {
        AuraSessionPlayer(Player delegate){super(delegate);}
        @Override public Player.Commands getAvailableCommands(){
            return super.getAvailableCommands().buildUpon()
                    .add(Player.COMMAND_SEEK_TO_NEXT)
                    .add(Player.COMMAND_SEEK_TO_PREVIOUS)
                    .add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                    .add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                    .build();
        }
        @Override public boolean hasNextMediaItem(){return true;}
        @Override public boolean hasPreviousMediaItem(){return true;}
        @Override public void seekToNext(){
            if(player!=null&&player.getMediaItemCount()>1)super.seekToNext();
            else AudioPlayerManager.INSTANCE.next();
        }
        @Override public void seekToPrevious(){
            if(player!=null&&player.getMediaItemCount()>1)super.seekToPrevious();
            else AudioPlayerManager.INSTANCE.previous();
        }
        @Override public void seekToNextMediaItem(){
            if(player!=null&&player.getMediaItemCount()>1)super.seekToNextMediaItem();
            else AudioPlayerManager.INSTANCE.next();
        }
        @Override public void seekToPreviousMediaItem(){
            if(player!=null&&player.getMediaItemCount()>1)super.seekToPreviousMediaItem();
            else AudioPlayerManager.INSTANCE.previous();
        }
    }

    private MediaItem folder(String id,String name,int mediaType){
        return new MediaItem.Builder().setMediaId(id).setMediaMetadata(new MediaMetadata.Builder()
                .setTitle(name).setIsPlayable(false).setIsBrowsable(true)
                .setMediaType(mediaType).build()).build();
    }

    private Set<String> downloadedIds(){
        Set<String> ids=DownloadManager.INSTANCE.getDownloaded().getValue();
        return ids==null?Collections.emptySet():ids;
    }
    private Map<String,Track> downloadedTracks(){
        Map<String,Track> tracks=DownloadManager.INSTANCE.getTracks().getValue();
        return tracks==null?Collections.emptyMap():tracks;
    }
    private Map<String,DownloadManager.OfflineCollection> offlineCollections(){
        Map<String,DownloadManager.OfflineCollection> collections=DownloadManager.INSTANCE.getCollections().getValue();
        return collections==null?Collections.emptyMap():collections;
    }
    private String collectionId(String key){
        return CAR_COLLECTION_PREFIX+Base64.getUrlEncoder().withoutPadding().encodeToString(key.getBytes(StandardCharsets.UTF_8));
    }
    private String collectionKey(String id){
        try{return new String(Base64.getUrlDecoder().decode(id.substring(CAR_COLLECTION_PREFIX.length())),StandardCharsets.UTF_8);}
        catch(Exception ignored){return "";}
    }
    private String playlistId(String id){
        try{return new String(Base64.getUrlDecoder().decode(id.substring(CAR_PLAYLIST_PREFIX.length())),StandardCharsets.UTF_8);}
        catch(Exception ignored){return "";}
    }
    private String playlistMediaId(String id){
        return CAR_PLAYLIST_PREFIX+Base64.getUrlEncoder().withoutPadding().encodeToString(id.getBytes(StandardCharsets.UTF_8));
    }
    private MediaItem offlineItem(String id,Track track){
        if(track==null||!downloadedIds().contains(id))return null;
        File file=DownloadManager.INSTANCE.localFile(this,id);
        if(!file.isFile()||!file.canRead())return null;
        MediaMetadata.Builder info=new MediaMetadata.Builder()
                .setTitle(track.getTitle())
                .setArtist(track.getArtist())
                .setAlbumTitle(track.getAlbum())
                .setIsBrowsable(false).setIsPlayable(true)
                .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC);
        String cover=track.getCoverUrl();
        if(cover.startsWith("https://"))info.setArtworkUri(Uri.parse(cover));
        return new MediaItem.Builder().setMediaId(CAR_OFFLINE_PREFIX+id)
                .setUri(Uri.fromFile(file)).setMediaMetadata(info.build()).build();
    }
    private MediaItem localItem(Track track){
        File file=LocalAudioManager.INSTANCE.localFile(this,track.getId());
        if(file==null||!file.isFile()||!file.canRead())return null;
        MediaMetadata.Builder info=new MediaMetadata.Builder().setTitle(track.getTitle())
                .setArtist(track.getArtist()).setAlbumTitle(track.getAlbum())
                .setIsBrowsable(false).setIsPlayable(true).setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC);
        return new MediaItem.Builder().setMediaId(CAR_LOCAL_PREFIX+track.getId())
                .setUri(Uri.fromFile(file)).setMediaMetadata(info.build()).build();
    }
    private MediaItem playlistTrackItem(Track track){
        if(track==null)return null;
        if("local".equals(track.getOrigin())||track.getId().startsWith("local:"))return localItem(track);
        if(downloadedIds().contains(track.getId())){
            MediaItem offline=offlineItem(track.getId(),downloadedTracks().get(track.getId()));
            if(offline!=null)return offline;
        }
        return sourceItem(track.getOrigin(),track);
    }
    private String sourceFolder(String source){return CAR_SOURCE_FOLDER_PREFIX+source;}
    private MediaItem sourceFolderItem(String source,String title){
        return folder(sourceFolder(source),title,MediaMetadata.MEDIA_TYPE_FOLDER_MIXED);
    }
    private MediaItem sourceItem(String source,Track track){
        if(track==null||track.getStreamUrl()==null||track.getStreamUrl().isBlank())return null;
        String id=CAR_SOURCE_PREFIX+source+":"+Base64.getUrlEncoder().withoutPadding()
                .encodeToString(track.getId().getBytes(StandardCharsets.UTF_8));
        MediaMetadata.Builder metadata=new MediaMetadata.Builder().setTitle(track.getTitle()).setArtist(track.getArtist())
                .setAlbumTitle(track.getAlbum()).setIsBrowsable(false).setIsPlayable(true).setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC);
        if(track.getCoverUrl()!=null&&(track.getCoverUrl().startsWith("https://")||track.getCoverUrl().startsWith("http://")))metadata.setArtworkUri(Uri.parse(track.getCoverUrl()));
        MediaItem item=new MediaItem.Builder().setMediaId(id).setUri(Uri.parse(track.getStreamUrl())).setMediaMetadata(metadata.build()).build();
        sourceTracks.put(id,track);
        return item;
    }
    private boolean isRemoteSourceFolder(String parent){
        return parent.equals(sourceFolder("deezer"))||parent.equals(sourceFolder("plex"))
                ||parent.equals(sourceFolder("emby"))||parent.equals(sourceFolder("jellyfin"));
    }
    private String sourceFromFolder(String parent){return parent.substring(CAR_SOURCE_FOLDER_PREFIX.length());}
    private String sourceFromMediaId(String mediaId){
        String value=mediaId.substring(CAR_SOURCE_PREFIX.length());
        int separator=value.indexOf(':');
        return separator<0?"":value.substring(0,separator);
    }
    private ListenableFuture<LibraryResult<com.google.common.collect.ImmutableList<MediaItem>>> loadSourceChildren(
            String parent,int page,int pageSize,@Nullable LibraryParams params){
        List<MediaItem> cached=sourceChildren.get(parent);
        if(cached!=null&&!cached.isEmpty()){
            lastCarBrowseParent=parent;
            int from=(int)Math.min(cached.size(),Math.max(0L,(long)page*pageSize));
            int to=Math.min(cached.size(),from+Math.max(0,pageSize));
            return Futures.immediateFuture(LibraryResult.ofItemList(cached.subList(from,to),params));
        }
        SettableFuture<LibraryResult<com.google.common.collect.ImmutableList<MediaItem>>> future=SettableFuture.create();
        String source=sourceFromFolder(parent);
        AndroidAutoSourceLoader.INSTANCE.load(this,source,tracks->{
            List<MediaItem> items=new ArrayList<>();
            for(Track track:tracks){MediaItem item=sourceItem(source,track);if(item!=null)items.add(item);}
            sourceChildren.put(parent,items);
            lastCarBrowseParent=parent;
            int from=(int)Math.min(items.size(),Math.max(0L,(long)page*pageSize));
            int to=Math.min(items.size(),from+Math.max(0,pageSize));
            future.set(LibraryResult.ofItemList(items.subList(from,to),params));
            return kotlin.Unit.INSTANCE;
        });
        return future;
    }
    private ListenableFuture<LibraryResult<com.google.common.collect.ImmutableList<MediaItem>>> loadPlaylistChildren(
            String parent,int page,int pageSize,@Nullable LibraryParams params){
        List<MediaItem> cached=sourceChildren.get(parent);
        if(cached!=null){
            lastCarBrowseParent=parent;
            int from=(int)Math.min(cached.size(),Math.max(0L,(long)page*pageSize));
            int to=Math.min(cached.size(),from+Math.max(0,pageSize));
            return Futures.immediateFuture(LibraryResult.ofItemList(cached.subList(from,to),params));
        }
        SettableFuture<LibraryResult<com.google.common.collect.ImmutableList<MediaItem>>> future=SettableFuture.create();
        AndroidAutoSourceLoader.INSTANCE.loadPlaylist(this,playlistId(parent),tracks->{
            List<MediaItem> items=new ArrayList<>();
            for(Track track:tracks){MediaItem item=playlistTrackItem(track);if(item!=null)items.add(item);}
            sourceChildren.put(parent,items);
            lastCarBrowseParent=parent;
            int from=(int)Math.min(items.size(),Math.max(0L,(long)page*pageSize));
            int to=Math.min(items.size(),from+Math.max(0,pageSize));
            future.set(LibraryResult.ofItemList(items.subList(from,to),params));
            return kotlin.Unit.INSTANCE;
        });
        return future;
    }
    private List<MediaItem> carChildren(String parent){
        List<MediaItem> all=new ArrayList<>();
        Set<String> downloaded=downloadedIds();
        Map<String,Track> tracks=downloadedTracks();
        Map<String,DownloadManager.OfflineCollection> collections=offlineCollections();
        if(CAR_ROOT.equals(parent)){
            all.add(folder(CAR_OFFLINE,"Offline downloads",MediaMetadata.MEDIA_TYPE_FOLDER_MIXED));
            all.add(folder(CAR_COLLECTIONS,"Offline collections",MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS));
            all.add(folder(CAR_LOCAL,"Local Files",MediaMetadata.MEDIA_TYPE_FOLDER_MIXED));
            PlaylistManager.INSTANCE.init(this);
            if(!PlaylistManager.INSTANCE.getUserPlaylists().getValue().isEmpty())
                all.add(folder(CAR_PLAYLISTS,"Playlists",MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS));
            if(!UserPreferences.INSTANCE.getDeezerArlToken(this).isBlank())all.add(sourceFolderItem("deezer","Deezer"));
            if(!UserPreferences.INSTANCE.getPlexAuthToken(this).isBlank())all.add(sourceFolderItem("plex","Plex"));
            if(UserPreferences.INSTANCE.isEmbyConnected(this))all.add(sourceFolderItem("emby","Emby"));
            if(UserPreferences.INSTANCE.isJellyfinConnected(this))all.add(sourceFolderItem("jellyfin","Jellyfin"));
        }else if(CAR_LOCAL.equals(parent)){
            List<Track> local=LocalAudioManager.INSTANCE.getLocalTracks().getValue();
            if(local!=null)for(Track track:local){MediaItem item=localItem(track);if(item!=null)all.add(item);}
        }else if(CAR_PLAYLISTS.equals(parent)){
            PlaylistManager.INSTANCE.init(this);
            for(com.aura.amp.ui.model.Playlist playlist:PlaylistManager.INSTANCE.getUserPlaylists().getValue()){
                all.add(folder(playlistMediaId(playlist.getId()),playlist.getName(),MediaMetadata.MEDIA_TYPE_PLAYLIST));
            }
        }else if(CAR_OFFLINE.equals(parent)){
            List<String> ids=new ArrayList<>(downloaded);
            ids.sort(Comparator.comparing(id->tracks.containsKey(id)?tracks.get(id).getTitle():id,String.CASE_INSENSITIVE_ORDER));
            for(String id:ids){
                MediaItem item=offlineItem(id,tracks.get(id));
                if(item!=null)all.add(item);
            }
        }else if(CAR_COLLECTIONS.equals(parent)){
            for(DownloadManager.OfflineCollection collection:collections.values()){
                boolean hasPlayable=collection.getTrackIds().stream().anyMatch(downloaded::contains);
                if(hasPlayable)all.add(folder(collectionId(collection.getKey()),
                    collection.getName(),MediaMetadata.MEDIA_TYPE_PLAYLIST));
            }
        }else if(parent.startsWith(CAR_COLLECTION_PREFIX)){
            String key=collectionKey(parent);
            DownloadManager.OfflineCollection collection=collections.get(key);
            if(collection!=null)for(String id:collection.getTrackIds()){
                MediaItem item=offlineItem(id,tracks.get(id));
                if(item!=null)all.add(item);
            }
        }
        return all;
    }
    private final MediaLibrarySession.Callback carCallback=new MediaLibrarySession.Callback(){
        @Override public ListenableFuture<LibraryResult<MediaItem>> onGetLibraryRoot(
            MediaLibrarySession session,MediaSession.ControllerInfo browser,
            @Nullable LibraryParams params){
            return Futures.immediateFuture(LibraryResult.ofItem(
                folder(CAR_ROOT,"AURA AMP",MediaMetadata.MEDIA_TYPE_FOLDER_MIXED),params));
        }
        @Override public ListenableFuture<LibraryResult<com.google.common.collect.ImmutableList<MediaItem>>> onGetChildren(
            MediaLibrarySession session,MediaSession.ControllerInfo browser,String parentId,
            int page,int pageSize,@Nullable LibraryParams params){
            if(isRemoteSourceFolder(parentId))return loadSourceChildren(parentId,page,pageSize,params);
            if(parentId.startsWith(CAR_PLAYLIST_PREFIX))return loadPlaylistChildren(parentId,page,pageSize,params);
            List<MediaItem> children=carChildren(parentId);
            if(parentId.startsWith(CAR_COLLECTION_PREFIX))lastCarBrowseParent=parentId;
            else if(CAR_LOCAL.equals(parentId))lastCarBrowseParent=CAR_LOCAL;
            else if(CAR_OFFLINE.equals(parentId))lastCarBrowseParent=CAR_OFFLINE;
            int from=(int)Math.min(children.size(),(long)page*pageSize);
            int to=Math.min(children.size(),from+pageSize);
            return Futures.immediateFuture(LibraryResult.ofItemList(children.subList(from,to),params));
        }
        @Override public ListenableFuture<LibraryResult<MediaItem>> onGetItem(
            MediaLibrarySession session,MediaSession.ControllerInfo browser,String mediaId){
            MediaItem target=null;
            if(CAR_ROOT.equals(mediaId))target=folder(CAR_ROOT,"AURA AMP",MediaMetadata.MEDIA_TYPE_FOLDER_MIXED);
            else if(CAR_OFFLINE.equals(mediaId))target=folder(CAR_OFFLINE,"Offline downloads",MediaMetadata.MEDIA_TYPE_FOLDER_MIXED);
            else if(CAR_COLLECTIONS.equals(mediaId))target=folder(CAR_COLLECTIONS,"Offline collections",MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS);
            else if(CAR_LOCAL.equals(mediaId))target=folder(CAR_LOCAL,"Local Files",MediaMetadata.MEDIA_TYPE_FOLDER_MIXED);
            else if(CAR_PLAYLISTS.equals(mediaId))target=folder(CAR_PLAYLISTS,"Playlists",MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS);
            else if(mediaId.startsWith(CAR_PLAYLIST_PREFIX)){
                String id=playlistId(mediaId);
                com.aura.amp.ui.model.Playlist playlist=null;
                for(com.aura.amp.ui.model.Playlist candidate:PlaylistManager.INSTANCE.getUserPlaylists().getValue())if(id.equals(candidate.getId())){playlist=candidate;break;}
                if(playlist!=null)target=folder(mediaId,playlist.getName(),MediaMetadata.MEDIA_TYPE_PLAYLIST);
            }
            else if(isRemoteSourceFolder(mediaId)){
                String source=sourceFromFolder(mediaId);
                target=sourceFolderItem(source,source.substring(0,1).toUpperCase()+source.substring(1));
            }else if(mediaId.startsWith(CAR_SOURCE_PREFIX))target=sourceItem(sourceFromMediaId(mediaId),sourceTracks.get(mediaId));
            else if(mediaId.startsWith(CAR_LOCAL_PREFIX)){
                String id=mediaId.substring(CAR_LOCAL_PREFIX.length());
                for(Track track:LocalAudioManager.INSTANCE.getLocalTracks().getValue())if(id.equals(track.getId())){target=localItem(track);break;}
            }
            else if(mediaId.startsWith(CAR_OFFLINE_PREFIX)){
                String id=mediaId.substring(CAR_OFFLINE_PREFIX.length());
                target=offlineItem(id,downloadedTracks().get(id));
            }else if(mediaId.startsWith(CAR_COLLECTION_PREFIX)){
                DownloadManager.OfflineCollection collection=offlineCollections().get(collectionKey(mediaId));
                if(collection!=null)target=folder(mediaId,collection.getName(),MediaMetadata.MEDIA_TYPE_PLAYLIST);
            }
            if(target==null)target=folder(CAR_ROOT,"AURA AMP",MediaMetadata.MEDIA_TYPE_FOLDER_MIXED);
            return Futures.immediateFuture(LibraryResult.ofItem(target,null));
        }
        @Override public ListenableFuture<List<MediaItem>> onAddMediaItems(
            MediaSession session,MediaSession.ControllerInfo controller,List<MediaItem> items){
            List<MediaItem> resolved=new ArrayList<>();
            for(MediaItem item:items){
                if(item.mediaId.startsWith(CAR_SOURCE_PREFIX)&&sourceTracks.containsKey(item.mediaId)){
                    MediaItem media=sourceItem(sourceFromMediaId(item.mediaId),sourceTracks.get(item.mediaId));
                    if(media!=null)resolved.add(media);
                }else if(item.mediaId.startsWith(CAR_OFFLINE_PREFIX)){
                    String id=item.mediaId.substring(CAR_OFFLINE_PREFIX.length());
                    MediaItem media=offlineItem(id,downloadedTracks().get(id));
                    if(media!=null)resolved.add(media);
                }else if(item.mediaId.startsWith(CAR_LOCAL_PREFIX)){
                    String id=item.mediaId.substring(CAR_LOCAL_PREFIX.length());
                    for(Track track:LocalAudioManager.INSTANCE.getLocalTracks().getValue())if(id.equals(track.getId())){
                        MediaItem media=localItem(track);if(media!=null)resolved.add(media);break;
                    }
                }else if(item.localConfiguration!=null)resolved.add(item);
            }
            // Supply the selected offline song and the following tracks as an Auto playback queue.
            if(items.size()==1&&resolved.size()==1&&(lastCarBrowseParent.equals(CAR_OFFLINE)
                    ||lastCarBrowseParent.equals(CAR_LOCAL)||lastCarBrowseParent.startsWith(CAR_COLLECTION_PREFIX)
                    ||isRemoteSourceFolder(lastCarBrowseParent)||lastCarBrowseParent.startsWith(CAR_PLAYLIST_PREFIX))){
                List<MediaItem> siblings=(isRemoteSourceFolder(lastCarBrowseParent)||lastCarBrowseParent.startsWith(CAR_PLAYLIST_PREFIX))
                        ?sourceChildren.getOrDefault(lastCarBrowseParent,Collections.emptyList())
                        :carChildren(lastCarBrowseParent);
                String selected=resolved.get(0).mediaId;
                int at=-1;
                for(int i=0;i<siblings.size();i++)if(selected.equals(siblings.get(i).mediaId)){at=i;break;}
                if(at>=0){
                    for(int i=at+1;i<siblings.size()&&resolved.size()<200;i++)resolved.add(siblings.get(i));
                }
            }
            return Futures.immediateFuture(resolved);
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        DownloadManager.INSTANCE.init(this);
        LocalAudioManager.INSTANCE.init(this);
        PlaylistManager.INSTANCE.init(this);
        ListeningStatsManager.INSTANCE.initialize(this);
        // Incremental, bounded streaming read-ahead: start promptly without
        // downloading whole songs. Do not persist private stream credentials.
        DefaultLoadControl loadControl = new DefaultLoadControl.Builder()
                .setBufferDurationsMs(12_000,25_000,1_000,2_000)
                .setTargetBufferBytes(8 * 1024 * 1024)
                .build();
        player = new ExoPlayer.Builder(this).setLoadControl(loadControl).build();
        sessionPlayer = new AuraSessionPlayer(player);
        player.setPreloadConfiguration(new ExoPlayer.PreloadConfiguration(2_000_000L));
        player.setAudioAttributes(new AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true);
        com.aura.amp.player.AuraEqualizerManager.INSTANCE.attachToAudioSession(this, player.getAudioSessionId());
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this,0,open,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        session = new MediaLibrarySession.Builder(this, sessionPlayer, carCallback).setSessionActivity(pi).build();
        player.addListener(new Player.Listener() {
            @Override public void onAudioSessionIdChanged(int audioSessionId) {
                com.aura.amp.player.AuraEqualizerManager.INSTANCE.attachToAudioSession(AuraMediaService.this, audioSessionId);
            }
            @Override public void onIsPlayingChanged(boolean state) {
                storeAndRefresh();
                setPlaybackStatsActive(state);
                setWidgetProgressActive(state);
            }
            @Override public void onMediaItemTransition(@Nullable MediaItem item,int reason){storeAndRefresh();}
            @Override public void onTracksChanged(androidx.media3.common.Tracks tracks){storeAndRefresh();}
            @Override public void onPlaybackStateChanged(int state){storeAndRefresh();}
            @Override public void onPositionDiscontinuity(Player.PositionInfo oldPosition, Player.PositionInfo newPosition, int reason){
                storeAndRefresh();
            }
            @Override public void onPlayerError(androidx.media3.common.PlaybackException error){
                android.util.Log.e("AuraAmpPlayback","Media3 failed to play the selected source",error);
                storeAndRefresh();
            }
        });
        if(player.isPlaying()){
            setPlaybackStatsActive(true);
            setWidgetProgressActive(true);
        }
    }
    private void storeAndRefresh(){
        if(player==null)return;
        MediaItem item=player.getCurrentMediaItem();
        String title=item==null||item.mediaMetadata.title==null?null:String.valueOf(item.mediaMetadata.title);
        String artist=item==null||item.mediaMetadata.artist==null?"":String.valueOf(item.mediaMetadata.artist);
        String album=item==null||item.mediaMetadata.albumTitle==null?"":String.valueOf(item.mediaMetadata.albumTitle);
        Uri artwork=item==null?null:item.mediaMetadata.artworkUri;
        Uri mediaUri=(item!=null&&item.localConfiguration!=null)?item.localConfiguration.uri:null;
        androidx.media3.common.Format audioFormat=player.getAudioFormat();
        String mimeType=audioFormat!=null?audioFormat.sampleMimeType:null;
        int sampleRate=audioFormat!=null?audioFormat.sampleRate:-1;
        int bitrate=audioFormat!=null?(audioFormat.bitrate>0?audioFormat.bitrate:audioFormat.averageBitrate):-1;
        int pcmEncoding=audioFormat!=null?audioFormat.pcmEncoding:-1;
        com.aura.amp.player.AudioPlayerManager.INSTANCE.updateFromExoFormat(
                mimeType,
                sampleRate,
                bitrate,
                pcmEncoding,
                mediaUri!=null?mediaUri.toString():null
        );
        long pos=Math.max(0L,player.getCurrentPosition());
        long dur=player.getDuration()>0L?player.getDuration():0L;
        AuraWidgetEngine.syncFromService(
                this,
                title,
                artist,
                album,
                player.isPlaying(),
                pos,
                dur,
                artwork!=null?artwork.toString():null,
                mediaUri!=null?mediaUri.toString():null,
                mimeType
        );
    }
    @Override public MediaLibrarySession onGetSession(MediaSession.ControllerInfo controllerInfo) {return session;}
    @Override public void onDestroy() {
        playbackStatsHandler.removeCallbacks(playbackStatsTicker);
        playbackStatsHandler.removeCallbacks(widgetProgressTicker);
        lastPlaybackStatsTickMs=0L;
        com.aura.amp.player.AuraEqualizerManager.INSTANCE.release();
        if(session!=null)session.release();
        if(player!=null)player.release();
        session=null;sessionPlayer=null;player=null;
        AuraAmpCompanionProvider.publish(null,null,false);
        super.onDestroy();
    }
}
