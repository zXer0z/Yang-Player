package com.yang.player.online;

import android.net.Uri;
import org.schabi.newpipe.extractor.*;
import org.schabi.newpipe.extractor.downloader.*;
import org.schabi.newpipe.extractor.search.SearchInfo;
import org.schabi.newpipe.extractor.search.SearchExtractor;
import org.schabi.newpipe.extractor.stream.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.GZIPInputStream;

/** YouTube identities stay stable; short-lived media URLs are resolved on demand. */
final class OnlineAudio {
    static final String UA="Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36";
    private static boolean initialized;
    private static final Map<String,Resolved> streams=new ConcurrentHashMap<>();
    private static final Map<String,Set<String>> failedItags=new ConcurrentHashMap<>();
    private static final Set<String> bypassFastPath=ConcurrentHashMap.newKeySet();
    private static final java.util.concurrent.atomic.AtomicBoolean warmed=new java.util.concurrent.atomic.AtomicBoolean(false);
    private static final Map<String,InfoEntry> infoCache=new ConcurrentHashMap<>();
    private static volatile String preferredClient=null;
    private static final class InfoEntry {
        final long created=android.os.SystemClock.elapsedRealtime();
        final FutureTask<StreamExtractor> page;
        final FutureTask<StreamInfo> task;
        InfoEntry(Uri uri){
            page=new FutureTask<>(()->{
                long start=android.os.SystemClock.elapsedRealtime();
                StreamExtractor extractor=NewPipe.getService(0).getStreamExtractor(watch(uri));
                extractor.fetchPage();
                android.util.Log.d("V60Online","Player page "+id(uri)+" in "+(android.os.SystemClock.elapsedRealtime()-start)+"ms");
                return extractor;
            });
            task=new FutureTask<>(()->{page.run();return StreamInfo.getInfo(page.get());});
        }
    }
    private static InfoEntry entry(Uri uri)throws Exception{
        init();String key=id(uri);InfoEntry entry=infoCache.get(key);if(entry!=null&&android.os.SystemClock.elapsedRealtime()-entry.created>30*60*1000L){infoCache.remove(key,entry);entry=null;}
        if(entry==null){InfoEntry candidate=new InfoEntry(uri);InfoEntry old=infoCache.putIfAbsent(key,candidate);entry=old==null?candidate:old;if(infoCache.size()>100)for(String other:infoCache.keySet())if(!other.equals(key)){infoCache.remove(other);break;}}
        return entry;
    }
    static StreamInfo info(Uri uri)throws Exception{
        InfoEntry entry=entry(uri);
        entry.task.run();try{return entry.task.get();}catch(Exception error){infoCache.remove(id(uri),entry);throw error;}
    }
    private static final Map<String,String> images=new ConcurrentHashMap<>();
    static void rememberImage(String key,String url){
        if(key==null||url==null)return;
        String upgraded=YouTubeArtworkUrl.upgrade(url);
        if(upgraded==null)return;
        String existing=images.get(key);
        if(YouTubeArtworkUrl.isHigherPriority(upgraded,existing))images.put(key,upgraded);
    }
    static String imageUrl(Uri uri){return uri==null?"":images.getOrDefault(uri.getLastPathSegment(),"");}
    static boolean isOnline(Uri uri){return uri!=null&&"yangyoutube".equals(uri.getScheme());}
    static synchronized void init()throws IOException{if(!initialized){
        NewPipe.init(new HttpDownloader());
        initialized=true;
    }}
    static String id(Uri uri)throws IOException{String id=uri.getLastPathSegment();if(!isOnline(uri)||id==null||!id.matches("[A-Za-z0-9_-]{11}"))throw new IOException("Enlace de YouTube no válido.");return id;}
    static void markFastPathFailed(Uri uri)throws IOException{
        String key=id(uri);
        if(bypassFastPath.size()>200)bypassFastPath.clear();
        bypassFastPath.add(key);
    }
    static void warmUpAsync(){
        if(!warmed.compareAndSet(false,true))return;
        Thread t=new Thread(InnerTubeAudioClient::warmUp,"YangOnlineWarmup");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }
    static void invalidate(Uri uri)throws IOException{
        String key=id(uri);
        streams.remove(key);
        infoCache.remove(key);
        failedItags.remove(key);
        if(bypassFastPath.size()>200)bypassFastPath.clear();
        bypassFastPath.add(key);
    }
    static void invalidateFormat(Uri uri,String failedUrl)throws IOException{
        String key=id(uri);
        String itag=extractQueryParam(failedUrl,"itag");
        if(itag!=null&&!itag.isEmpty()){
            Set<String> blocked=failedItags.computeIfAbsent(key,k->ConcurrentHashMap.newKeySet());
            blocked.add(itag);
            if(blocked.size()>=2){
                if(bypassFastPath.size()>200)bypassFastPath.clear();
                bypassFastPath.add(key);
            }
            streams.remove(key);
        }else{
            invalidate(uri);
        }
    }
    static void invalidateInfo(Uri uri)throws IOException{infoCache.remove(id(uri));}
    static String watch(Uri uri)throws IOException{return "https://www.youtube.com/watch?v="+id(uri);}
    static long computeExpiryElapsedMs(String url,long nowElapsedMs,long nowEpochSec){
        long fallback=5L*60*1000L;
        String expireRaw=extractQueryParam(url,"expire");
        if(expireRaw!=null&&!expireRaw.isEmpty()){
            try{
                long expireSec=Long.parseLong(expireRaw);
                long remainingSec=expireSec-nowEpochSec;
                if(remainingSec>360L){
                    long ttlMs=Math.min(4L*60*60*1000L,(remainingSec-300L)*1000L);
                    return nowElapsedMs+ttlMs;
                }
            }catch(NumberFormatException ignored){}
        }
        return nowElapsedMs+fallback;
    }
    static long computeProbeOffset(long total){
        if(total>1_600_000L)return Math.min(total-1024L,Math.max(1_572_864L,total/2L));
        if(total>512L*1024L)return total/2L;
        return 0L;
    }
    static String extractQueryParam(String url,String name){
        if(url==null||name==null)return null;
        int q=url.indexOf('?');
        if(q<0||q+1>=url.length())return null;
        int hash=url.indexOf('#',q+1);
        String query=hash>q?url.substring(q+1,hash):url.substring(q+1);
        String prefix=name+"=";
        int start=0;
        while(start<=query.length()){
            int amp=query.indexOf('&',start);
            String pair=amp<0?query.substring(start):query.substring(start,amp);
            if(pair.startsWith(prefix))return pair.substring(prefix.length());
            if(amp<0)break;
            start=amp+1;
        }
        return null;
    }
    static final class Resolved {
        final String url;
        final String userAgent;
        final long duration;
        final long created;
        final long expiresAtElapsedMs;
        Resolved(String url,long duration){
            this(url,UA,duration);
        }
        Resolved(String url,String userAgent,long duration){
            this.url=url;
            this.userAgent=(userAgent!=null&&!userAgent.trim().isEmpty())?userAgent:UA;
            this.duration=duration;
            this.created=android.os.SystemClock.elapsedRealtime();
            this.expiresAtElapsedMs=computeExpiryElapsedMs(url,this.created,System.currentTimeMillis()/1000L);
        }
    }
    static Resolved resolve(Uri uri)throws IOException{
        String key=id(uri);long now=android.os.SystemClock.elapsedRealtime();
        Resolved cached=streams.get(key);
        if(cached!=null&&now<cached.expiresAtElapsedMs)return cached;
        Set<String> blocked=failedItags.getOrDefault(key,Collections.emptySet());
        if(!bypassFastPath.contains(key)){
            long fastStart=android.os.SystemClock.elapsedRealtime();
            InnerTubeAudioClient.Result fast=InnerTubeAudioClient.resolve(key,blocked,null);
            if(fast!=null){
                android.util.Log.d("V60Online","FastPath "+key+" via "+fast.getClientName()+" itag="+fast.getItag()+" in "+(android.os.SystemClock.elapsedRealtime()-fastStart)+"ms");
                if(fast.getThumbnailUrl()!=null)rememberImage(key,fast.getThumbnailUrl());
                return rememberStream(key,new Resolved(fast.getUrl(),fast.getUserAgent(),fast.getDurationMs()));
            }
        }
        init();
        try{
            InfoEntry entry=entry(uri);
            entry.page.run();
            StreamExtractor info;
            try { info=entry.page.get(); } catch(Exception error) { infoCache.remove(key,entry);throw error; }
            if(info.getStreamType()!=StreamType.VIDEO_STREAM)throw new IOException("Por ahora el modo online admite vídeos publicados, no directos.");
            blocked=failedItags.getOrDefault(key,Collections.emptySet());
            List<AudioStream> candidates=new ArrayList<>();
            Exception audioError=null;
            List<AudioStream> audioStreams;
            try { audioStreams=info.getAudioStreams(); }
            catch(Exception error) { audioError=error;audioStreams=Collections.emptyList(); }
            for(AudioStream audio:audioStreams){
                if(!compatible(audio))continue;
                String itag=extractQueryParam(audio.getContent(),"itag");
                if(itag!=null&&blocked.contains(itag))continue;
                candidates.add(audio);
            }
            candidates.sort(Comparator.comparingInt(OnlineAudio::audioScore).reversed());
            Stream best=null;
            for(AudioStream candidate:candidates){
                if(accessible(candidate)){best=candidate;break;}
            }
            // Some uploads expose audio only inside a progressive video container.
            if(best==null)for(VideoStream video:info.getVideoStreams()){
                if(video.isVideoOnly()||!compatible(video))continue;
                String itag=extractQueryParam(video.getContent(),"itag");
                if(itag!=null&&blocked.contains(itag))continue;
                if(accessible(video)){best=video;break;}
            }
            if(best==null){
                failedItags.remove(key);
                infoCache.remove(key,entry);
                throw new IOException("YouTube no entregó audio reproducible para este video.",audioError);
            }
            Resolved result=rememberStream(key,new Resolved(best.getContent(),info.getLength()*1000L));rememberImage(key,YouTubeArtworkUrl.bestFromImages(info.getThumbnails()));return result;
        }catch(IOException e){throw e;}catch(Exception|LinkageError e){
            for(Throwable cause=e;cause!=null;cause=cause.getCause()){
                if(cause instanceof org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException){
                    FileNotFoundException unavailable=new FileNotFoundException("YouTube no ofrece audio reproducible para este video.");
                    unavailable.initCause(e);
                    throw unavailable;
                }
            }
            throw new IOException("No se pudo obtener el audio de YouTube. Revisa la conexión; el servicio puede limitar la extracción o requerir una actualización. "+e.getClass().getSimpleName(),e);
        }
    }
    static Resolved resolveSameItag(Uri uri,String requiredItag)throws IOException{
        if(requiredItag==null||requiredItag.isEmpty()){
            throw new IOException("No se pudo recuperar el mismo formato de audio.");
        }
        String key=id(uri);
        streams.remove(key);
        if(!bypassFastPath.contains(key)){
            long fastStart=android.os.SystemClock.elapsedRealtime();
            InnerTubeAudioClient.Result fast=InnerTubeAudioClient.resolve(key,Collections.emptySet(),requiredItag);
            if(fast!=null){
                android.util.Log.d("V60Online","FastPath refresh "+key+" via "+fast.getClientName()+" itag="+fast.getItag()+" in "+(android.os.SystemClock.elapsedRealtime()-fastStart)+"ms");
                return rememberStream(key,new Resolved(fast.getUrl(),fast.getUserAgent(),fast.getDurationMs()));
            }
        }
        init();
        infoCache.remove(key);
        try{
            InfoEntry entry=entry(uri);
            entry.page.run();
            StreamExtractor info;
            try { info=entry.page.get(); } catch(Exception error) { infoCache.remove(key,entry);throw error; }
            Stream matched=null;
            for(AudioStream audio:info.getAudioStreams()){
                if(!compatible(audio))continue;
                if(requiredItag.equals(extractQueryParam(audio.getContent(),"itag"))&&accessible(audio)){
                    matched=audio;break;
                }
            }
            if(matched==null)for(VideoStream video:info.getVideoStreams()){
                if(video.isVideoOnly()||!compatible(video))continue;
                if(requiredItag.equals(extractQueryParam(video.getContent(),"itag"))&&accessible(video)){
                    matched=video;break;
                }
            }
            if(matched==null){
                throw new IOException("El formato de audio original (itag="+requiredItag+") ya no está disponible.");
            }
            return rememberStream(key,new Resolved(matched.getContent(),info.getLength()*1000L));
        }catch(IOException e){throw e;}catch(Exception|LinkageError e){
            throw new IOException("No se pudo renovar el formato de audio (itag="+requiredItag+").",e);
        }
    }
    private static boolean accessible(Stream stream)throws IOException{
        String content=stream.getContent();
        long total=0L;
        try{
            String clen=extractQueryParam(content,"clen");
            if(clen!=null&&!clen.isEmpty())total=Long.parseLong(clen);
        }catch(Exception ignored){}
        long start=computeProbeOffset(total);
        long end=total>0L?Math.min(total-1L,start+1023L):1023L;
        String itag=extractQueryParam(content,"itag");
        String client=extractQueryParam(content,"c");
        HttpURLConnection connection=(HttpURLConnection)new URL(content).openConnection();
        connection.setConnectTimeout(4000);
        connection.setReadTimeout(4000);
        connection.setRequestProperty("User-Agent",UA);
        connection.setRequestProperty("Range","bytes="+start+"-"+end);
        connection.setRequestProperty("Accept-Encoding","identity");
        try{
            int status=connection.getResponseCode();
            android.util.Log.d("V60Online","Audio format "+itag+" client "+client+" status "+status+" range "+start+"-"+end);
            if(status==403||status==410)return false;
            if(status!=200&&status!=206)throw new IOException("YouTube respondió con HTTP "+status);
            if(client!=null&&!client.isEmpty())preferredClient=client;
            return true;
        }finally{connection.disconnect();}
    }
    private static boolean compatible(Stream stream){
        if(!stream.isUrl()||stream.getDeliveryMethod()!=DeliveryMethod.PROGRESSIVE_HTTP)return false;
        Uri uri=Uri.parse(stream.getContent());
        return "https".equals(uri.getScheme())&&uri.getHost()!=null&&uri.getHost().endsWith(".googlevideo.com");
    }
    private static int audioScore(AudioStream audio){
        int score=Math.max(audio.getAverageBitrate(),audio.getBitrate()/1000);
        if(String.valueOf(audio.getAudioTrackType()).contains("ORIGINAL"))score+=10000;
        String client=extractQueryParam(audio.getContent(),"c");
        if(preferredClient!=null&&preferredClient.equals(client))score+=50000;
        return score;
    }
    private static synchronized Resolved rememberStream(String key,Resolved candidate){
        long now=android.os.SystemClock.elapsedRealtime();
        Resolved existing=streams.get(key);if(existing!=null&&now<existing.expiresAtElapsedMs)return existing;
        streams.remove(key);while(streams.size()>=200){String oldest=null;long created=Long.MAX_VALUE;for(Map.Entry<String,Resolved> entry:streams.entrySet())if(entry.getValue().created<created){created=entry.getValue().created;oldest=entry.getKey();}if(oldest==null)break;streams.remove(oldest);}
        streams.put(key,candidate);return candidate;
    }
    static final class SearchPage {
        final List<OnlineTrack> songs;
        final String correctedQuery;
        final Page nextPage;
        SearchPage(List<OnlineTrack> songs, String correctedQuery, Page nextPage) {
            this.songs = songs;
            this.correctedQuery = correctedQuery == null ? "" : correctedQuery;
            this.nextPage = Page.isValid(nextPage) ? nextPage : null;
        }
    }
    static List<String> suggestions(String query)throws Exception{
        init();String text=query.trim();if(text.length()<2||text.length()>200||text.contains("://"))return Collections.emptyList();
        List<String> result=new ArrayList<>();for(String value:NewPipe.getService(0).getSuggestionExtractor().suggestionList(text)){
            if(value!=null&&!value.trim().isEmpty()&&!result.contains(value))result.add(value);if(result.size()==6)break;
        }return result;
    }
    static List<OnlineTrack> search(String query)throws Exception{return searchPage(query).songs;}
    static List<OnlineTrack> related(OnlineTrack seed)throws Exception{
        init();StreamInfo info=info(seed.uri);List<OnlineTrack> result=new ArrayList<>();
        for(InfoItem item:info.getRelatedItems())if(item instanceof StreamInfoItem){
            StreamInfoItem stream=(StreamInfoItem)item;if(stream.getStreamType()!=StreamType.VIDEO_STREAM||stream.getDuration()<30)continue;
            String key=Uri.parse(stream.getUrl()).getQueryParameter("v");if(key==null||!key.matches("[A-Za-z0-9_-]{11}"))continue;
            result.add(new OnlineTrack(Uri.parse("yangyoutube://watch/"+key),stream.getName(),stream.getUploaderName(),"YouTube",key,stream.getDuration()*1000L));rememberImage(key,YouTubeArtworkUrl.bestFromImages(stream.getThumbnails()));if(result.size()==20)break;
        }
        return result;
    }
    static SearchPage searchPage(String query)throws Exception{
        init();List<OnlineTrack> songs=new ArrayList<>();StreamingService service=NewPipe.getService(0);
        String video=null;
        if(query.startsWith("https://")||query.startsWith("http://")){
            Uri link=Uri.parse(query);String host=link.getHost();if(host==null||!(host.equals("youtu.be")||host.equals("youtube.com")||host.endsWith(".youtube.com")))throw new IOException("Pega un enlace de YouTube o escribe una búsqueda.");
            if(host.equals("youtu.be"))video=link.getLastPathSegment();else if(link.getPath()!=null&&(link.getPath().startsWith("/shorts/")||link.getPath().startsWith("/live/")))video=link.getLastPathSegment();else video=link.getQueryParameter("v");
            if(video==null||!video.matches("[A-Za-z0-9_-]{11}"))throw new IOException("Usa un enlace a un vídeo individual de YouTube.");
            Uri uri=Uri.parse("yangyoutube://watch/"+video);StreamInfo info=StreamInfo.getInfo(service,watch(uri));rememberImage(video,YouTubeArtworkUrl.bestFromImages(info.getThumbnails()));songs.add(new OnlineTrack(uri,info.getName(),info.getUploaderName(),"YouTube",video,info.getDuration()*1000L));return new SearchPage(songs,"",null);
        }
        SearchExtractor extractor=service.getSearchExtractor(query,Collections.singletonList("videos"),"");
        // This overload of SearchInfo.getInfo reads an already fetched extractor.
        // Without fetchPage, NewPipe collects the uninitialized-page exceptions
        // internally and returns an empty list instead of throwing them.
        extractor.fetchPage();
        SearchInfo found=SearchInfo.getInfo(extractor);
        return searchResults(found.getRelatedItems(), found.getErrors(), found.getSearchSuggestion(), found.isCorrectedSearch(), found.getNextPage());
    }
    static SearchPage searchMore(String query, Page page) throws Exception {
        init();
        StreamingService service = NewPipe.getService(0);
        var handler = service.getSearchQHFactory().fromQuery(query, Collections.singletonList("videos"), "");
        var more = SearchInfo.getMoreItems(service, handler, page);
        return searchResults(more.getItems(), more.getErrors(), "", false, more.getNextPage());
    }
    private static SearchPage searchResults(List<InfoItem> items, List<Throwable> errors, String suggestion,
                                            boolean corrected, Page nextPage) throws IOException {
        if(items.isEmpty()&&!errors.isEmpty()){
            Throwable cause=errors.get(0);
            android.util.Log.w("V60Online","No search results could be extracted",cause);
            throw new IOException("No se pudieron leer los resultados de YouTube. Revisa la conexión; el servicio puede requerir actualizar NewPipeExtractor. ("+cause.getClass().getSimpleName()+")",cause);
        }
        List<OnlineTrack> songs = new ArrayList<>();
        for (InfoItem item : items) {
            if (!(item instanceof StreamInfoItem stream) || stream.getStreamType() != StreamType.VIDEO_STREAM) continue;
            String key = Uri.parse(stream.getUrl()).getQueryParameter("v");
            if (key == null || !key.matches("[A-Za-z0-9_-]{11}")) continue;
            Uri uri = Uri.parse("yangyoutube://watch/" + key);
            songs.add(new OnlineTrack(uri, stream.getName(), stream.getUploaderName(), "YouTube", key, Math.max(0, stream.getDuration()) * 1000L));
            rememberImage(key, YouTubeArtworkUrl.bestFromImages(stream.getThumbnails()));
        }
        return new SearchPage(songs, corrected ? suggestion : "", nextPage);
    }
    private static byte[] read(InputStream in,int limit)throws IOException{if(in==null)return new byte[0];ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] data=new byte[8192];int n;while((n=in.read(data))!=-1){if(out.size()+n>limit)throw new IOException("La respuesta online es demasiado grande.");out.write(data,0,n);}return out.toByteArray();}
    private static final class HttpDownloader extends Downloader {
        public Response execute(Request request)throws IOException{
            URL url=new URL(request.url());for(int redirects=0;redirects<6;redirects++){
                if(!"https".equals(url.getProtocol()))throw new IOException("El servicio devolvió una conexión no segura.");HttpURLConnection c=(HttpURLConnection)url.openConnection();c.setInstanceFollowRedirects(false);c.setConnectTimeout(15000);c.setReadTimeout(20000);c.setRequestMethod(request.httpMethod());c.setRequestProperty("User-Agent",UA);c.setRequestProperty("Accept-Encoding","gzip");
                for(Map.Entry<String,List<String>> header:request.headers().entrySet())for(String value:header.getValue())c.addRequestProperty(header.getKey(),value);
                try{byte[] body=request.dataToSend();if(body!=null&&body.length>0){c.setDoOutput(true);try(OutputStream out=c.getOutputStream()){out.write(body);}}int code=c.getResponseCode();if(code>=300&&code<400&&c.getHeaderField("Location")!=null){url=new URL(url,c.getHeaderField("Location"));continue;}if(code==429)throw new IOException("YouTube limitó las peticiones. Espera antes de reintentar.");InputStream raw=code>=400?c.getErrorStream():c.getInputStream();String text="";if(raw!=null)try(InputStream in="gzip".equalsIgnoreCase(c.getContentEncoding())?new GZIPInputStream(raw):raw){text=new String(read(in,12*1024*1024),java.nio.charset.StandardCharsets.UTF_8);}return new Response(code,c.getResponseMessage(),c.getHeaderFields(),text,url.toString());}finally{c.disconnect();}
            }throw new IOException("Demasiadas redirecciones del servicio.");
        }
    }
}

