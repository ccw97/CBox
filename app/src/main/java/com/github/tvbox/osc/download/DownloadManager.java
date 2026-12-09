package com.github.tvbox.osc.download;

import android.content.Context;
import android.widget.Toast;

import com.github.tvbox.osc.bean.CacheTask;
import com.github.tvbox.osc.util.LOG;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;


/**
 * 离线缓存下载管理：单例，任务列表持久化，支持直链视频与 m3u8 下载。
 *
 * <p>逻辑移植自 TVBoxOS2 的 {@code util/DownloadManager}，该实现已踩完 16 个坑
 * （见 TVBoxOS2/TODO.md 问题 2），此处保持一致，不重新发明。
 *
 * <p><b>与来源的主要差异</b>：网络层从 {@code HttpURLConnection} 换成 A 的
 * {@code com.github.catvod.net.OkHttp}。原因有二：
 * <ol>
 *   <li>{@code HttpURLConnection} 在 Android 4.4 上默认不启用 TLS 1.2，
 *       https 下载会全部失败；A 的 {@code OkHttp} 已带 {@code SSLSocketFactoryCompat}
 *       兼容层。</li>
 *   <li>能复用 A 配置的代理（{@code ProxySelector}）与 DoH DNS。</li>
 * </ol>
 */
public class DownloadManager {

    private static final String KEY_TASKS = "cache_task_list";
    private static volatile DownloadManager instance;

    /** 双任务并发下载，避免单线程排队导致大量任务一直等待。 */
    private final ExecutorService executor = Executors.newFixedThreadPool(2);
    private final List<CacheTask> tasks = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final Map<String, Future<?>> jobs = new HashMap<>();


    /** 下载请求的 tag，便于统一取消。 */
    private static final String TAG = "tvbox-download";

    public interface OnTaskChangeListener {
        void onChanged();
    }

    private OnTaskChangeListener listener;

    public static DownloadManager getInstance() {
        if (instance == null) {
            synchronized (DownloadManager.class) {
                if (instance == null) instance = new DownloadManager();
            }
        }
        return instance;
    }

    private DownloadManager() {
        load();
    }

    private void load() {
        List<CacheTask> saved = com.orhanobut.hawk.Hawk.get(KEY_TASKS, new ArrayList<CacheTask>());
        if (saved != null) {
            tasks.clear();
            for (CacheTask t : saved) {
                if (t.offlineStore) {
                    if (t.state == CacheTask.STATE_WAIT || t.state == CacheTask.STATE_DOWNLOADING)
                        t.state = CacheTask.STATE_PAUSED;
                    tasks.add(t);
                    continue;
                }
                // 重启后未完成的任务没有线程在下载，标记失败避免永久卡在"下载中"，且允许重新入队
                if (t.state == CacheTask.STATE_WAIT || t.state == CacheTask.STATE_DOWNLOADING) {
                    t.state = CacheTask.STATE_FAILED;
                    t.errorMsg = "下载已中断, 请重新缓存";
                    // 清理半成品文件, 避免重启残留大文件占用空间(下载不支持断点续传, 重试会重新下载)
                    try {
                        File f = new File(t.filePath);
                        if (f.exists()) f.delete();
                    } catch (Throwable ignored) {
                    }
                } else if (t.state == CacheTask.STATE_PAUSED) {
                    // 已暂停任务: 保持暂停状态, 文件已清理
                    try {
                        File f = new File(t.filePath);
                        if (f.exists()) f.delete();
                    } catch (Throwable ignored) {
                    }
                }
                tasks.add(t);
            }
        }
    }

    private synchronized void save() {
        com.orhanobut.hawk.Hawk.put(KEY_TASKS, new ArrayList<>(tasks));
    }

    public void setOnTaskChangeListener(OnTaskChangeListener l) {
        this.listener = l;
    }

    private void notifyChanged() {
        save();
        if (listener != null) {
            try {
                listener.onChanged();
            } catch (Throwable ignored) {
            }
        }
    }

    public List<CacheTask> getTasks() {
        return new ArrayList<>(tasks);
    }

    /**
     * 添加下载任务(直链视频)。
     *
     * @return true=已加入缓存列表, false=未加入(重复/不支持/参数错误)
     */
    public boolean addTask(Context context, String name, String url) {
        return addTask(context, name, url, null, false);
    }

    /**
     * 添加下载任务(带播放参数 headers, 复用播放成功的鉴权)。
     */
    public boolean addTask(Context context, String name, String url, Map<String, String> headers) {
        return addTask(context, name, url, headers, false);
    }

    public boolean addTask(Context context, String name, String url, Map<String, String> headers, boolean silent) {
        return addTask(context, name, url, headers, silent, null, 0);
    }

    /**
     * 添加下载任务(全参数)。
     *
     * @param silent        true=静默入队(重复任务不弹Toast), 用于播放页自动缓存
     * @param pic           视频缩略图(缓存管理页分组显示)
     * @param bandwidthPref 码率偏好(0=默认最小码率; >0 选不低于该码率的子流, 用于画质选择)
     */
    public boolean addTask(Context context, String name, String url, Map<String, String> headers, boolean silent, String pic, long bandwidthPref) {
        return addTask(context, name, url, headers, silent, pic, bandwidthPref, "");
    }

    public synchronized boolean addTask(Context context, String name, String url, Map<String, String> headers,
            boolean silent, String pic, long bandwidthPref, String origin) {
        // 清理 TVBox 三合一地址: 真实URL@播放方式@名称@集数, 取@前的http地址
        url = normalizeUrl(url);
        if (url == null || url.trim().isEmpty()) {
            if (!silent) Toast.makeText(context, "播放地址为空, 无法缓存", Toast.LENGTH_SHORT).show();
            return false;
        }
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            if (!silent) Toast.makeText(context, "该地址需播放器解析, 播放本集后会自动缓存", Toast.LENGTH_SHORT).show();
            return false;
        }
        for (CacheTask existing : tasks) {
            if (url.equals(existing.url) && android.text.TextUtils.equals(name, existing.name)
                    && android.text.TextUtils.equals(origin, existing.origin == null ? "" : existing.origin)
                    && bandwidthPref == existing.bandwidthPref && java.util.Objects.equals(headers, existing.headers)) {
                if (existing.state == CacheTask.STATE_FAILED) {
                    retryTask(context, existing);
                    return true;
                }
                if (!silent) Toast.makeText(context, "该任务已在缓存列表中", Toast.LENGTH_SHORT).show();
                return false;
            }
        }
        String id = System.currentTimeMillis() + "_" + (int) (Math.random() * 10000);
        String lower = url.toLowerCase();
        String ext = ".mp4";
        if (lower.contains(".mkv")) ext = ".mkv";
        else if (lower.contains(".avi")) ext = ".avi";
        else if (lower.contains(".flv")) ext = ".flv";
        else if (lower.contains(".ts")) ext = ".ts";
        else if (lower.contains(".mov")) ext = ".mov";
        else if (lower.contains(".webm")) ext = ".webm";
        File dir = getCacheDir(context);
        if (!dir.exists()) dir.mkdirs();
        String safeName = name == null ? "视频" : name.replaceAll("[\\\\/:*?\"<>|]", "_");
        File out = new File(dir, safeName + "_" + id + ext);
        int n = 1;
        while (out.exists()) {
            out = new File(dir, safeName + "_" + (n++) + ext);
        }
        CacheTask task = new CacheTask(id, name == null ? "视频" : name, url, out.getAbsolutePath());
        if (headers != null && !headers.isEmpty()) {
            task.headers = new HashMap<>(headers);
        }
        task.origin = origin;
        task.pic = pic;
        task.bandwidthPref = bandwidthPref;
        tasks.add(0, task);
        notifyChanged();
        LOG.i("缓存:入队 " + name);
        startDownload(context, task);
        return true;
    }

    /**
     * 是否存在相同地址的未完成任务(用于详情页重复点击检测)。
     */
    public boolean isTaskExist(String url) {
        String n = normalizeUrl(url);
        if (n == null) return false;
        for (CacheTask t : tasks) {
            if (t.state == CacheTask.STATE_DONE || t.state == CacheTask.STATE_FAILED) continue;
            String tu = normalizeUrl(t.url);
            if (tu != null && tu.equals(n)) return true;
        }
        return false;
    }

    /**
     * 重试失败任务: 重置状态/进度, 删除半成品文件, 重新入队下载。
     */
    public synchronized void retryTask(Context context, CacheTask task) {
        if (task == null) return;
        if (task.state != CacheTask.STATE_FAILED) return;
        task.state = CacheTask.STATE_WAIT;
        task.errorMsg = null;
        if (!task.offlineStore) {
            task.progress = 0;
            task.total = 0;
        }
        try {
            File f = new File(task.filePath);
            if (f.exists()) f.delete();
        } catch (Throwable ignored) {
        }
        notifyChanged();
        LOG.i("缓存:重试 " + task.name);
        startDownload(context, task);
    }

    /**
     * 暂停任务: 标记暂停, 下载循环检测到后中止并删除半成品(不支持断点, 继续将重新下载)。
     */
    public synchronized void pauseTask(CacheTask task) {
        if (task == null) return;
        if (task.state != CacheTask.STATE_WAIT && task.state != CacheTask.STATE_DOWNLOADING) return;
        task.state = CacheTask.STATE_PAUSED;
        cancelTask(task);
        task.errorMsg = null;
        try {
            File f = new File(task.filePath);
            if (f.exists()) f.delete();
        } catch (Throwable ignored) {
        }
        LOG.i("缓存:暂停 " + task.name);
        notifyChanged();
    }

    /**
     * 继续暂停的任务: 重新入队下载(从头开始)。
     */
    public synchronized void resumeTask(Context context, CacheTask task) {
        if (task == null) return;
        if (task.state != CacheTask.STATE_PAUSED) return;
        task.state = CacheTask.STATE_WAIT;
        task.errorMsg = null;
        if (!task.offlineStore) {
            task.progress = 0;
            task.total = 0;
        }
        LOG.i("缓存:继续 " + task.name);
        startDownload(context, task);
        notifyChanged();
    }

    /**
     * 清理 TVBox 三合一地址(真实URL@播放方式@名称@集数等), 取@前的http地址。
     */
    public static String normalizeUrl(String url) {
        if (url == null) return null;
        String u = url.trim();
        Matcher legacy = Pattern.compile("@[0-9]+@[^@]+@[^@]+$").matcher(u);
        int at = legacy.find() ? legacy.start() : -1;
        if (at > 0) {
            String head = u.substring(0, at);
            if (head.startsWith("http://") || head.startsWith("https://")) {
                return head;
            }
        }
        return u;
    }
    /**
     * 下载完成探测文件类型并修正扩展名: 0=无效(文本/HTML), 1=MP4(ftyp), 2=TS(0x47同步), 3=其他二进制。
     */
    private int detectFileType(String path) {
        try {
            RandomAccessFile raf = new RandomAccessFile(path, "r");
            byte[] head = new byte[512];
            int n = raf.read(head);
            raf.close();
            if (n < 8) return 0;
            // 先检测 HTML/文本, 避免假阳性
            if (isHtmlResponse(head, n)) return 0;
            // MP4: ftyp box @ offset 4
            if (head[4] == 'f' && head[5] == 't' && head[6] == 'y' && head[7] == 'p') return 1;
            // MKV/WebM: 0x1A45DFA3
            if (head[0] == 0x1A && head[1] == 0x45 && head[2] == (byte) 0xDF && head[3] == (byte) 0xA3) return 1;
            // TS: 188字节对齐, 连续3个同步字节 0x47
            if (n > 376 && head[0] == 0x47 && head[188] == 0x47 && head[376] == 0x47) return 2;
            // FLV: "FLV" 签名
            if (head[0] == 'F' && head[1] == 'L' && head[2] == 'V') return 1;
            // RIFF/AVI: "RIFF" 后跟 "AVI "
            if (head[0] == 'R' && head[1] == 'I' && head[2] == 'F' && head[3] == 'F'
                    && head[8] == 'A' && head[9] == 'V' && head[10] == 'I' && head[11] == ' ') return 1;
            // 文本内容(HTML/JSON/错误页等)判定为无效
            boolean text = true;
            for (int i = 0; i < n; i++) {
                byte b = head[i];
                if (b == 0 || (b < 9) || (b > 13 && b < 32)) {
                    text = false;
                    break;
                }
            }
            if (text) return 0;
            return 3;
        } catch (Throwable th) {
            return 3;
        }
    }

    /**
     * 下载完成后校验内容并修正扩展名(TS流存为.mp4会导致无法播放)。
     */
    private void verifyAndFix(CacheTask task) throws Exception {
        int type = detectFileType(task.filePath);
        String lower = task.filePath.toLowerCase();
        boolean isMp4 = lower.endsWith(".mp4");
        boolean isTs = lower.endsWith(".ts");
        if (type == 0) {
            throw new IOException("下载内容不是有效视频(可能为防盗链页面或地址已失效)");
        }
        if (type == 2 && isMp4) {
            // TS内容误存为mp4 -> 改扩展名为ts后播放器才能识别
            String newPath = task.filePath.substring(0, task.filePath.lastIndexOf('.')) + ".ts";
            File f = new File(task.filePath);
            File nf = new File(newPath);
            if (f.renameTo(nf)) {
                task.filePath = newPath;
            }
        } else if (type == 1 && isTs) {
            String newPath = task.filePath.substring(0, task.filePath.lastIndexOf('.')) + ".mp4";
            File f = new File(task.filePath);
            File nf = new File(newPath);
            if (f.renameTo(nf)) {
                task.filePath = newPath;
            }
        }
    }

    /**
     * 开始下载(后台线程)。
     * - 直链(mp4/mkv等): 流式下载
     * - m3u8(HLS): 按清单分片写入任务缓存
     */
    private synchronized void startDownload(Context context, CacheTask task) {
        java.util.concurrent.FutureTask<Void> job = new java.util.concurrent.FutureTask<Void>(() -> {
            runDownload(task);
            return null;
        }) {
            @Override protected void done() {
                synchronized (DownloadManager.this) {
                    if (jobs.get(task.id) == this) jobs.remove(task.id);
                }
            }
        };
        jobs.put(task.id, job);
        executor.execute(job);
    }

    private void runDownload(CacheTask task) {
        // Rapid pause/resume can enqueue a successor while the cancelled writer is unwinding.
        synchronized (task) {
            if (task.deleted || task.state != CacheTask.STATE_WAIT || Thread.currentThread().isInterrupted()) return;
            task.state = CacheTask.STATE_DOWNLOADING;
            task.errorMsg = null;
            notifyChanged();
            try {
                String path = task.url.toLowerCase(java.util.Locale.ROOT);
                if (task.offlineStore || path.contains(".m3u8") || path.contains("/m3u8")) {
                    downloadOffline(task);
                } else if (path.contains(".mp4") && prepareMp4(task)) {
                    downloadOffline(task);
                } else {
                    downloadDirect(task);
                }
            } catch (Exception e) {
                if (task.deleted || task.state != CacheTask.STATE_DOWNLOADING || Thread.currentThread().isInterrupted()) return;
                synchronized (this) {
                    if (task.deleted || task.state != CacheTask.STATE_DOWNLOADING || Thread.currentThread().isInterrupted()) return;
                    task.state = CacheTask.STATE_FAILED;
                    task.errorMsg = e.getMessage() == null ? "缓存中断，可重试" : e.getMessage()
                            .replaceAll("https?://[^\\s]+", "[媒体地址]");
                    notifyChanged();
                }
            }
        }
    }

    private boolean prepareMp4(CacheTask task) throws IOException {
        okhttp3.Request.Builder req = new okhttp3.Request.Builder().url(task.url).tag(taskTag(task));
        applyHeaders(req, task.headers);
        req.header("Range", "bytes=0-0");
        try (okhttp3.Response response = client().newCall(req.build()).execute()) {
            String range = response.header("Content-Range", "");
            String tag = response.header("ETag", "");
            if (response.code() != 206 || !range.matches("bytes 0-0/[1-9][0-9]*")
                    || !tag.startsWith("\"") || !tag.endsWith("\"")) return false;
            task.total = Long.parseLong(range.substring(range.indexOf('/') + 1));
            task.entityTag = tag;
            task.mediaUrl = task.url;
            return true;
        }
    }

    private void downloadOffline(CacheTask task) throws IOException, InterruptedException {
        task.offlineStore = true;
        OfflineMedia media = OfflineMedia.acquire(task);
        final long[] sample = {android.os.SystemClock.elapsedRealtime(), task.progress};
        task.downloadBytesPerSecond = 0;
        try {
            OfflineMedia.Progress progress = (bytes, pct) -> {
                if (task.deleted || task.state != CacheTask.STATE_DOWNLOADING || Thread.currentThread().isInterrupted())
                    throw new java.io.InterruptedIOException("下载已暂停");
                task.progress = bytes;
                task.downloadedPercent = Math.min(pct, 99);
                long now = android.os.SystemClock.elapsedRealtime();
                long elapsed = now - sample[0];
                if (pct == -1) notifyChanged();
                if (elapsed >= 1000) {
                    task.downloadBytesPerSecond = Math.max(0, (bytes - sample[1]) * 1000 / elapsed);
                    sample[0] = now;
                    sample[1] = bytes;
                    notifyChanged();
                }
            };
            if (task.entityTag == null) media.downloadHls(progress);
            else media.downloadMp4(progress);
            progress.update(media.bytes(), 100);
            synchronized (this) {
                if (task.deleted || task.state != CacheTask.STATE_DOWNLOADING || Thread.currentThread().isInterrupted()) return;
                if (task.entityTag == null) task.total = task.progress;
                task.downloadedPercent = 100;
                task.state = CacheTask.STATE_DONE;
                notifyChanged();
            }
        } finally {
            task.downloadBytesPerSecond = 0;
            media.release();
        }
    }

    /**
     * 直链视频流式下载。
     */
    private void downloadDirect(CacheTask task) throws Exception {
        okhttp3.Request.Builder builder = new okhttp3.Request.Builder().url(task.url).tag(taskTag(task)).get();
        applyHeaders(builder, task.headers);
        long total;
        long done = 0;
        okhttp3.Response response = client().newCall(builder.build()).execute();
        try {
            int code = response.code();
            if (code / 100 != 2) {
                throw new IOException("HTTP " + code);
            }
            // Content-Type 预检: 如果明确返回 text/html，几乎可以肯定是防盗链/错误页
            String contentType = response.header("Content-Type");
            if (contentType != null && contentType.toLowerCase().contains("text/html")) {
                throw new IOException("响应为HTML页面(非视频流), 可能地址已失效或需鉴权");
            }
            if (response.body() != null && response.peekBody(7).string().startsWith("#EXTM3U")) {
                response.close();
                downloadOffline(task);
                return;
            }
            total = response.body() == null ? 0 : response.body().contentLength();
            InputStream is = response.body() == null ? null : response.body().byteStream();
            if (is == null) throw new IOException("空响应体");
            try (InputStream stream = is; FileOutputStream fos = new FileOutputStream(task.filePath)) {
            byte[] buf = new byte[256 * 1024];
            int len;
            long lastNotify = 0;
            // 前 512 字节先缓冲, 用于检测是否为 HTML 错误页
            byte[] peekBuf = new byte[512];
            int peekLen = 0;
            boolean peekChecked = false;
            // 停滞检测: 每120秒检查窗口增量, 下载量<1MB视为停滞(极慢但不断流), 自动中止释放线程
            long checkTime = System.currentTimeMillis();
            long checkDone = 0;
            while ((len = is.read(buf)) > 0) {
                // 暂停检测: 用户暂停时中止下载
                if (task.deleted || task.state != CacheTask.STATE_DOWNLOADING || Thread.currentThread().isInterrupted()) {
                    throw new IOException("已暂停");
                }
                // 首块数据检测是否为 HTML 错误页
                if (!peekChecked) {
                    int copy = Math.min(len, peekBuf.length - peekLen);
                    System.arraycopy(buf, 0, peekBuf, peekLen, copy);
                    peekLen += copy;
                    if (peekLen >= peekBuf.length || len >= buf.length) {
                        peekChecked = true;
                        if (isHtmlResponse(peekBuf, peekLen)) {
                            fos.close();
                            is.close();
                            try { new File(task.filePath).delete(); } catch (Throwable ig) {}
                            throw new IOException("响应为HTML页面(非视频流), 可能地址已失效或需鉴权");
                        }
                    }
                }
                fos.write(buf, 0, len);
                done += len;
                task.progress = done;
                task.total = total;
                long now = System.currentTimeMillis();
                if (now - checkTime >= 120000) {
                    long gained = done - checkDone;
                    if (gained < 1024 * 1024) {
                        throw new IOException("下载停滞(120秒仅下载" + (gained / 1024) + "KB), 已中止释放线程");
                    }
                    checkTime = now;
                    checkDone = done;
                }
                if (now - lastNotify > 400) {
                    lastNotify = now;
                    notifyChanged();
                }
            }
            }
        } finally {
            response.close();
        }
        synchronized (this) {
            if (task.deleted || task.state != CacheTask.STATE_DOWNLOADING || Thread.currentThread().isInterrupted()) return;
            if (total > 0 && total != done) throw new IOException("文件下载不完整");
            verifyAndFix(task);
            task.state = CacheTask.STATE_DONE;
            task.progress = done;
            task.total = total > 0 ? total : done;
            notifyChanged();
        }
    }

    /**
     * 检测字节数据是否为 HTML 响应(错误页/防盗链页面)。
     */
    static boolean isHtmlResponse(byte[] data, int len) {
        if (len < 6) return false;
        // 转小写比较
        String s = new String(data, 0, Math.min(len, 256), java.nio.charset.StandardCharsets.ISO_8859_1).toLowerCase();
        // HTML 特征
        if (s.contains("<html") || s.contains("<!doctype") || s.contains("<body") || s.contains("<head")) return true;
        // JSON 错误响应特征 (如 {"code":403})
        if (s.trim().startsWith("{") && (s.contains("\"code\"") || s.contains("\"error\"") || s.contains("\"msg\""))) return true;
        return false;
    }
    /**
     * 相对地址 -> 绝对地址(基于 m3u8 URL)。
     */
    static String resolveUrl(String base, String path) {
        if (path.startsWith("http://") || path.startsWith("https://")) return path;
        try {
            return new java.net.URL(new java.net.URL(base), path).toString();
        } catch (Throwable th) {
            return path;
        }
    }

    /**
     * 删除任务: 取消下载并删除文件。
     */
    public synchronized void removeTask(Context context, String id) {
        CacheTask found = null;
        for (CacheTask t : tasks) {
            if (t.id != null && t.id.equals(id)) {
                found = t;
                break;
            }
        }
        if (found != null) {
            // 取消该任务在途的请求: 每个任务有独立 tag, 不会误伤其它下载
            OfflineMedia.remove(found);
            cancelTask(found);
            tasks.remove(found);
            LOG.i("缓存:删除 " + found.name);
            try {
                File f = new File(found.filePath);
                if (f.exists()) f.delete();
            } catch (Throwable ignored) {
            }
            notifyChanged();
        }
    }

    /**
     * 每个任务独立的请求 tag。
     *
     * <p>OkHttp 的 {@code cancel(tag)} 会取消所有带该 tag 的请求。如果所有任务
     * 共用一个 tag，删掉一个任务就会把其它正在下载的任务一起干掉。
     * 所以按任务 id 派生 tag，做到精确取消。
     */
    private static String taskTag(CacheTask task) {
        String id = task == null ? null : task.id;
        return TAG + ":" + (id == null ? "0" : id);
    }

    /**
     * 取消某个任务的在途请求。
     *
     * <p>OkHttp 的 {@code cancel} 只会让正在进行的调用抛 IOException，
     * 已经进到文件写入循环里的部分靠状态检查兜底。
     */
    private synchronized void cancelTask(CacheTask task) {
        if (task == null) return;
        Future<?> job = jobs.remove(task.id);
        if (job != null) job.cancel(true);
        try {
            com.github.catvod.net.OkHttp.cancel(client(), taskTag(task));
        } catch (Throwable ignored) {
        }
    }

    /**
     * 缓存目录: 应用外部私有目录, 无需存储权限。
     */
    public static File getCacheDir(Context context) {
        File dir = context.getExternalFilesDir("cache_videos");
        if (dir == null) dir = new File(context.getFilesDir(), "cache_videos");
        return dir;
    }

    /**
     * 清空全部任务: 删除所有任务记录及其文件(正在下载的文件可能删除失败, 由下载结束逻辑兜底)。
     */
    public synchronized void clearAll() {
        for (CacheTask t : tasks) {
            OfflineMedia.remove(t);
            cancelTask(t);
            try {
                File f = new File(t.filePath);
                if (f.exists()) f.delete();
            } catch (Throwable ignored) {
            }
        }
        tasks.clear();
        LOG.i("缓存:清空全部");
        notifyChanged();
    }

    /**
     * 当前缓存占用总字节(统计实际存在的文件)。
     */
    public long getTotalSize() {
        long total = 0;
        for (CacheTask task : tasks) total += taskSize(task);
        return total;
    }

    public static long taskSize(CacheTask task) {
        if (task.offlineStore) return Math.max(0, task.progress);
        return task.filePath == null ? 0 : new File(task.filePath).length();
    }

    /** 日志用体积格式化(如 123.4MB)。 */
    private static String formatSizeForLog(long bytes) {
        if (bytes <= 0) return "0B";
        double mb = bytes / 1024.0 / 1024.0;
        if (mb < 1024) return String.format(java.util.Locale.getDefault(), "%.1fMB", mb);
        return String.format(java.util.Locale.getDefault(), "%.2fGB", mb / 1024.0);
    }

    /**
     * 下载专用客户端: 独立超时 + 独立 tag, 避免与主流程互相干扰。
     */
    static okhttp3.OkHttpClient client() {
        return com.github.catvod.net.OkHttp.client(TimeUnit.SECONDS.toMillis(30));
    }

    /**
     * 透传播放参数(UA/Cookie/Referer等, 保证与播放一致)。
     *
     * <p>这是 B 的 TODO.md 第 ① 条踩坑：防盗链源不带头会 404。
     */
    private static void applyHeaders(okhttp3.Request.Builder builder, Map<String, String> headers) {
        builder.header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36");
        if (headers != null && !headers.isEmpty()) {
            for (Map.Entry<String, String> e : headers.entrySet()) {
                if (e.getKey() == null || e.getValue() == null) continue;
                String k = e.getKey().toLowerCase();
                if (k.equals("user-agent")) {
                    builder.header("User-Agent", e.getValue());
                } else if (k.equals("referer")) {
                    builder.header("Referer", e.getValue());
                } else if (k.equals("cookie")) {
                    builder.header("Cookie", e.getValue());
                } else {
                    builder.header(e.getKey(), e.getValue());
                }
            }
        }
    }

}
