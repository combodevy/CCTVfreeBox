package com.example.cctvofficialnavigator;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.pm.ApplicationInfo;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.ConsoleMessage;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.google.android.exoplayer2.ExoPlayer;
import com.google.android.exoplayer2.MediaItem;
import com.google.android.exoplayer2.PlaybackException;
import com.google.android.exoplayer2.Player;
import com.google.android.exoplayer2.source.MediaSource;
import com.google.android.exoplayer2.source.hls.HlsMediaSource;
import com.google.android.exoplayer2.upstream.DefaultHttpDataSource;
import com.google.android.exoplayer2.video.VideoSize;

import org.json.JSONTokener;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Remote-first Android TV navigator for official CCTV live web pages.
 *
 * - Most channels load official tv.cctv.com / tv.gxtv.cn pages inside WebView with fullscreen CSS/JS.
 * - CCTV-6 (yangshipin.cn desktop page) intercepts clean HLS (_fhd.m3u8) and plays natively via
 *   ExoPlayer + TextureView to avoid WebView SurfaceView overlay rendering issues on Android TV.
 * - Encrypted CMG WASM streams (_web.m3u8) stay in WebView.
 */
public final class MainActivity extends Activity {
    private static final String TAG = "CCTV-TV";
    private static final String SAVED_CHANNEL_INDEX = "channel_index";
    private static final long CHANNEL_HINT_DURATION_MS = 1800L;

    /**
     * 桌面 Chrome UA。仅对央视频桌面端直播页 (yangshipin.cn/tv/home?pid=*) 使用,
     * 其余频道一律保持系统默认移动 UA。
     */
    private static final String DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36";

    /**
     * 央视频桌面端专属 JS 工具函数（幂等挂载到 window.__ysh，避免在多处重复定义）。
     * 所有函数第一行检查 _is()，非 yangshipin 页面零执行零影响。
     */
    private static final String YSH_HELPERS_JS =
            "(function(){" +
            "  if(window.__ysh)return;" +
            "  var lastLogKey='';" +
            "  var lastTextScanTs=0;" +
            "  function isYsh(){" +
            "    try{return (location.host||'').indexOf('yangshipin')>=0||!!document.querySelector('video[id^=myvideo],.video-js,.video-con,[id*=vodbox]');}catch(e){return false;}" +
            "  }" +
            "  function lockScroll(){" +
            "    if(!isYsh())return;" +
            "    try{window.scrollTo(0,0);}catch(e){}" +
            "    try{document.documentElement.scrollTop=0;document.documentElement.scrollLeft=0;}catch(e){}" +
            "    try{document.body.scrollTop=0;document.body.scrollLeft=0;}catch(e){}" +
            "  }" +
            "  function fakeClickPlay(){" +
            "    if(!isYsh()||window.__yshClick)return;" +
            "    window.__yshClick=1;" +
            "    var btns=document.querySelectorAll('.vjs-big-play-button,.cmg-play-btn,.btn-play,.play-btn,[class*=big][class*=play],[class*=vjs][class*=play],.play.play2,.videoFull,.full.full2,.play');" +
            "    for(var i=0;i<btns.length;i++){" +
            "      try{btns[i].dispatchEvent(new MouseEvent('click',{bubbles:true,cancelable:true,view:window}));}" +
            "      catch(e){try{btns[i].click();}catch(e2){}}" +
            "    }" +
            "    var vs=document.querySelectorAll('video[id^=myvideo],video');" +
            "    for(var j=0;j<vs.length;j++){" +
            "      try{vs[j].muted=true;vs[j].play();}catch(e){}" +
            "      try{vs[j].dispatchEvent(new MouseEvent('click',{bubbles:true,cancelable:true,view:window}));}catch(e){}" +
            "    }" +
            "  }" +
            "  function forceVisibleDetach(){" +
            "    if(!isYsh())return;" +
            "    var vs2=document.querySelectorAll('video[id^=myvideo],video');" +
            // 关键：在 Vue 尚未挂载出 <video> 之前，绝不隐藏 #app 或抽离容器，避免破坏页面初始化
            "    if(!vs2||vs2.length===0)return;" +
            "    var hideSels=[" +
            "      '#app','.container[data-v-03d5f916]','.y-full-bg','.y-full-control','.y-full-control-btn'," +
            "      '.volume-muted-tip-container','.video-status-tip','.y-player-gift-list','.y-player-danmu'," +
            "      '.y-player-side-panel','.y-player-bottom-bar'," +
            "      '[class*=loading]','[class*=spinner]','[class*=mask]','[class*=overlay]','[class*=splash]','[class*=watermark]'," +
            "      '#loading','.loading','.spinner','.mask','.overlay','.cmg-loading','.ysp-loading','.ysp-spinner','.tv-loading','.live-loading'," +
            "      '[id*=loading]','[id*=spinner]','[id*=mask]','[id*=overlay]'," +
            "      '.progress-bar','.buffer','[class*=buffer]'" +
            "    ];" +
            // 仅抽离确实包含 <video> 的播放器容器，绝不抽离包含版权页的 .tv-home
            "    var sel=['.video-js','.video-con','[id^=vodbox]','.tv-main-con-l-vid','.tv-main-con-l'];" +
            "    var el=null;var hitIdx=-1;" +
            "    for(var si=0;si<sel.length;si++){" +
            "      try{var e=document.querySelector(sel[si]);if(e&&e.querySelector&&e.querySelector('video')){el=e;hitIdx=si;break;}}catch(err){}" +
            "    }" +
            "    if(el){" +
            "      if(el.parentNode&&el.parentNode!==document.body){" +
            "        try{el.parentNode.removeChild(el);document.body.insertBefore(el,document.body.firstChild);}catch(err){}" +
            "      }" +
            "      try{" +
            "        el.style.setProperty('position','fixed','important');el.style.setProperty('left','0','important');el.style.setProperty('top','0','important');" +
            "        el.style.setProperty('width','100vw','important');el.style.setProperty('height','100vh','important');" +
            "        el.style.setProperty('min-width','100vw','important');el.style.setProperty('min-height','100vh','important');" +
            "        el.style.setProperty('max-width','none','important');el.style.setProperty('max-height','none','important');" +
            "        el.style.setProperty('overflow','visible','important');el.style.setProperty('z-index','2147483647','important');" +
            "        el.style.setProperty('background','#000','important');el.style.setProperty('display','block','important');" +
            "        el.style.setProperty('visibility','visible','important');el.style.setProperty('opacity','1','important');" +
            "        el.style.setProperty('transform','none','important');el.style.setProperty('margin','0','important');el.style.setProperty('padding','0','important');" +
            "      }catch(err){}" +
            "    }" +
            // 隐藏装饰与遮罩（querySelectorAll 全量处理，同时跳过任何包含 <video> 的元素）
            "    for(var hi=0;hi<hideSels.length;hi++){" +
            "      try{" +
            "        var hns=document.querySelectorAll(hideSels[hi]);" +
            "        for(var hj=0;hj<hns.length;hj++){" +
            "          var hn=hns[hj];" +
            "          if(!hn||hn===el||hn.tagName==='VIDEO'||(hn.querySelector&&hn.querySelector('video')))continue;" +
            "          hn.style.setProperty('display','none','important');" +
            "          hn.style.setProperty('visibility','hidden','important');" +
            "          hn.style.setProperty('opacity','0','important');" +
            "          hn.style.setProperty('z-index','-1','important');" +
            "        }" +
            "      }catch(err){}" +
            "    }" +
            // 限频扫描“加载中/Loading”叶子节点（至多每 1 秒一次，且视频正常出画面后跳过）
            "    var hasPlayingVideo=false;" +
            "    for(var vi=0;vi<vs2.length;vi++){" +
            "      try{" +
            "        var vv=vs2[vi];" +
            "        if(!vv.paused&&vv.videoWidth>0)hasPlayingVideo=true;" +
            "        vv.style.setProperty('position','relative','important');" +
            "        vv.style.setProperty('width','100%','important');vv.style.setProperty('height','100%','important');" +
            "        vv.style.setProperty('min-width','100%','important');vv.style.setProperty('min-height','100%','important');" +
            "        vv.style.setProperty('max-width','none','important');vv.style.setProperty('max-height','none','important');" +
            "        vv.style.setProperty('left','0','important');vv.style.setProperty('top','0','important');" +
            "        vv.style.setProperty('object-fit','contain','important');" +
            "        vv.style.setProperty('background','#000','important');vv.style.setProperty('display','block','important');" +
            "        vv.style.setProperty('visibility','visible','important');vv.style.setProperty('opacity','1','important');" +
            "        vv.style.setProperty('transform','none','important');vv.style.setProperty('overflow','visible','important');" +
            "        vv.style.setProperty('margin','0','important');vv.style.setProperty('padding','0','important');" +
            "        if(vv.readyState>=2&&!vv.__cctvRebuildSurface){vv.__cctvRebuildSurface=1;try{vv.pause();vv.play();}catch(err2){}}" +
            "      }catch(err){}" +
            "    }" +
            "    var now=Date.now();" +
            "    if(!hasPlayingVideo&&now-lastTextScanTs>=1000){" +
            "      lastTextScanTs=now;" +
            "      try{" +
            "        var allNodes=document.querySelectorAll('div,span,p');" +
            "        for(var ni=0;ni<allNodes.length&&ni<4000;ni++){" +
            "          var nn=allNodes[ni];" +
            "          if(nn.children&&nn.children.length>0)continue;" +
            "          var txt=(nn.innerText||nn.textContent||'').trim();" +
            "          if(txt.length>0&&txt.length<40&&(txt.indexOf('加载中')>=0||txt.indexOf('Loading')>=0||txt.indexOf('LOADING')>=0||txt.indexOf('全力加载')>=0||txt.indexOf('缓冲')>=0)){" +
            "            nn.style.setProperty('display','none','important');nn.style.setProperty('visibility','hidden','important');" +
            "          }" +
            "        }" +
            "      }catch(e){}" +
            "    }" +
            // 仅在关键状态变化时输出一条日志，避免每 200ms 刷爆 logcat
            "    var v0=vs2.length>0?vs2[0]:null;" +
            "    var logKey=hitIdx+'|'+vs2.length+'|'+(v0?(v0.videoWidth+'x'+v0.videoHeight+':'+v0.readyState+':'+v0.paused):'none');" +
            "    if(logKey!==lastLogKey){" +
            "      lastLogKey=logKey;" +
            "      try{console.log('[CCTV6_STEP2_SEL] hitIdx='+hitIdx+' sel='+(hitIdx>=0?sel[hitIdx]:'none')+' videos='+vs2.length);}catch(e){}" +
            "      if(v0){" +
            "        var vr=v0.getBoundingClientRect();" +
            "        try{console.log('[CCTV6_VIDEO_0] id='+(v0.id||'')+' rect='+Math.round(vr.width)+'x'+Math.round(vr.height)+' vW='+v0.videoWidth+' vH='+v0.videoHeight+' readyS='+v0.readyState+' paused='+v0.paused+' muted='+v0.muted);}catch(e){}" +
            "      }" +
            "    }" +
            "  }" +
            "  window.__ysh={is:isYsh,lockScroll:lockScroll,fakeClickPlay:fakeClickPlay,forceVisibleDetach:forceVisibleDetach};" +
            "})();";

    private WebView webView;
    private TextView channelHint;
    private TextView progressHint;
    private ScrollView channelListScroll;
    private LinearLayout channelListItems;
    private TextView numberInputHint;
    private FrameLayout rootContainer;

    private int channelIndex;
    private final Runnable hideChannelHint = () -> channelHint.setVisibility(View.GONE);
    private final Runnable hideProgressHint = () -> progressHint.setVisibility(View.GONE);
    private final Handler handler = new Handler(Looper.getMainLooper());

    // 触屏手势检测（频道列表隐藏时：单击打开列表，上滑下一台，下滑上一台）
    private GestureDetector gestureDetector;

    // 频道列表状态
    private boolean channelListVisible = false;
    private int selectedListIndex = 0;
    private List<Integer> sortedChannelIndices;

    // 数字输入：按数字键直接跳频道，3秒延迟支持两位数
    private final StringBuilder pendingNumber = new StringBuilder();
    private Runnable numberInputTimeoutRunnable;

    // 后台定时诊断线程（避免被 WebView 主线程阻塞）
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
    private final List<ScheduledFuture<?>> pendingChecks = new ArrayList<>();

    // 跨线程共享状态（shouldInterceptRequest / scheduler / UI thread）
    private volatile String capturedM3u8Url;
    private volatile boolean hlsPlayerInjected;
    private volatile int loadGeneration = 0;
    private volatile boolean currentUseExoOnM3u8 = false;
    private volatile boolean exoPlayerActive = false;
    private volatile boolean isDestroyed = false;

    // 生命周期暂停标记
    private boolean pausedByLifecycle = false;

    // HTML5 全屏自定义视图
    private View customFullscreenView;
    private WebChromeClient.CustomViewCallback customFullscreenCallback;

    /** 当前预期加载的官方 URL，用于防重定向比对 */
    private String expectedOfficialUrl;

    // CCTV-6 yangshipin 桌面端原生播放器
    private ExoPlayer exoPlayer;
    private TextureView exoPlayerView;
    private int exoVideoWidth = 0;
    private int exoVideoHeight = 0;
    private float exoPixelWidthHeightRatio = 1.0f;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        Window window = getWindow();
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            WindowManager.LayoutParams lp = window.getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            window.setAttributes(lp);
        }

        setContentView(R.layout.activity_main);
        webView = findViewById(R.id.live_web_view);
        channelHint = findViewById(R.id.channel_hint);
        progressHint = findViewById(R.id.progress_hint);
        channelListScroll = findViewById(R.id.channel_list_scroll);
        channelListItems = findViewById(R.id.channel_list_items);
        numberInputHint = findViewById(R.id.number_input_hint);
        rootContainer = findViewById(R.id.root_container);
        webView.setBackgroundColor(Color.BLACK);

        // 容器尺寸变化时重新适配 ExoPlayer TextureView 宽高比
        rootContainer.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if ((r - l) != (or - ol) || (b - t) != (ob - ot)) {
                updateExoPlayerViewAspectRatio();
            }
        });

        channelIndex = savedInstanceState == null ? 0 : savedInstanceState.getInt(SAVED_CHANNEL_INDEX, 0);
        buildSortedChannelList();

        gestureDetector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            private static final int SWIPE_THRESHOLD = 100;
            private static final int SWIPE_VELOCITY_THRESHOLD = 100;

            @Override
            public boolean onSingleTapConfirmed(MotionEvent e) {
                if (!channelListVisible) {
                    showChannelList();
                    return true;
                }
                return false;
            }

            @Override
            public boolean onFling(MotionEvent e1, MotionEvent e2, float velocityX, float velocityY) {
                if (channelListVisible || e1 == null || e2 == null) return false;
                float diffY = e2.getY() - e1.getY();
                if (Math.abs(diffY) > SWIPE_THRESHOLD && Math.abs(velocityY) > SWIPE_VELOCITY_THRESHOLD) {
                    if (diffY < 0) {
                        switchRelativeChannel(1);
                    } else {
                        switchRelativeChannel(-1);
                    }
                    return true;
                }
                return false;
            }
        });

        configureWebView();
        enterImmersiveMode();
        loadChannel(channelIndex);
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void configureWebView() {
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setUserAgentString(null);
        settings.setLoadsImagesAutomatically(true);
        settings.setBlockNetworkImage(false);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            settings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        }

        webView.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        try {
            webView.setBackgroundColor(Color.TRANSPARENT);
        } catch (Throwable ignored) {
        }
        try {
            settings.setSupportZoom(false);
            settings.setBuiltInZoomControls(false);
            webView.setInitialScale(100);
        } catch (Throwable ignored) {
        }
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);

        // 仅在 Debug 构建下开启 WebView 远程调试
        boolean isDebuggable = (getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0;
        WebView.setWebContentsDebuggingEnabled(isDebuggable);

        webView.setWebChromeClient(new LoggingWebChromeClient(this));
        webView.setWebViewClient(new WebViewClient() {
            private int redirectRetryCount = 0;
            private static final int MAX_REDIRECT_RETRY = 3;

            private boolean handleOverrideUrlLoading(String url) {
                if (url == null || "about:blank".equals(url)) return false;
                // 防重定向核心 1/2：拦截跳向 m.yangshipin.cn
                if (isMobileYangshipinDomain(url) && expectedOfficialUrl != null
                        && needsDesktopUA(expectedOfficialUrl)) {
                    if (redirectRetryCount < MAX_REDIRECT_RETRY) {
                        redirectRetryCount++;
                        Log.w(TAG, "拦截到跳 m.yangshipin.cn, 重试第 " + redirectRetryCount + " 次 -> " + expectedOfficialUrl);
                        loadYangshipinWithHeaders(expectedOfficialUrl);
                        return true;
                    } else {
                        Log.e(TAG, "防重定向重试已达 " + MAX_REDIRECT_RETRY + " 次上限, 放行");
                    }
                }
                // 仅允许官方白名单域名在 WebView 内加载，拦截第三方跳转
                return !isOfficialCctvUrl(url);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return handleOverrideUrlLoading(request == null || request.getUrl() == null
                        ? null : request.getUrl().toString());
            }

            @SuppressWarnings("deprecation")
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                // 兼容 Android 6.0 (API 23)，该版本不回调 WebResourceRequest 重载
                return handleOverrideUrlLoading(url);
            }

            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                super.onPageStarted(view, url, favicon);
                if (url == null || "about:blank".equals(url) || exoPlayerActive) return;
                Log.d(TAG, "onPageStarted -> " + shortenUrl(url));
                // 防重定向核心 2/2：URL 层面兜底
                if (isMobileYangshipinDomain(url) && expectedOfficialUrl != null
                        && needsDesktopUA(expectedOfficialUrl) && redirectRetryCount < MAX_REDIRECT_RETRY) {
                    redirectRetryCount++;
                    Log.w(TAG, "onPageStarted 发现被重定向到 m.yangshipin.cn, 重试第 " + redirectRetryCount + " 次");
                    final int gen = loadGeneration;
                    final String target = expectedOfficialUrl;
                    handler.post(() -> {
                        if (!isDestroyed && gen == loadGeneration && !exoPlayerActive) {
                            loadYangshipinWithHeaders(target);
                        }
                    });
                    return;
                }
                redirectRetryCount = 0;
                injectDocumentWritePatch(view);
                injectM3u8Capture(view);
                injectFastLoading(view);
                injectAutoFullscreen(view);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                if (url == null || "about:blank".equals(url) || exoPlayerActive) return;
                Log.d(TAG, "onPageFinished -> " + shortenUrl(url));
                if (isMobileYangshipinDomain(url) && expectedOfficialUrl != null
                        && needsDesktopUA(expectedOfficialUrl) && redirectRetryCount < MAX_REDIRECT_RETRY) {
                    redirectRetryCount++;
                    Log.w(TAG, "onPageFinished 仍在 m.yangshipin.cn, 第 " + redirectRetryCount + " 次重加载");
                    final int gen = loadGeneration;
                    final String target = expectedOfficialUrl;
                    handler.postDelayed(() -> {
                        if (!isDestroyed && gen == loadGeneration && !exoPlayerActive) {
                            loadYangshipinWithHeaders(target);
                        }
                    }, 300);
                    return;
                }
                injectAutoFullscreen(view);
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                if (isDestroyed || request == null || request.getUrl() == null) return null;
                final int reqGen = loadGeneration;
                final boolean useExo = currentUseExoOnM3u8;
                String url = request.getUrl().toString();
                if (isM3u8Url(url)) {
                    if (reqGen == loadGeneration && capturedM3u8Url == null) {
                        capturedM3u8Url = url;
                        Log.i(TAG, "拦截到 m3u8: " + url);
                    }
                    boolean isEncryptedWebM3u8 = url.contains("_web.m3u8");
                    boolean willCallExo = useExo && !exoPlayerActive && !isEncryptedWebM3u8;
                    String streamTag = isEncryptedWebM3u8 ? "CMG加密流(WebView)" : "HLS清流(ExoPlayer)";
                    Log.i(TAG, "M3U8 " + (willCallExo ? "SWITCH_EXO" : "KEEP_WEBVIEW") + " [" + streamTag + "] " + shortenUrl(url));
                    if (willCallExo) {
                        final String finalM3u8Url = url;
                        handler.post(() -> {
                            if (isDestroyed || reqGen != loadGeneration || exoPlayerActive || !currentUseExoOnM3u8) {
                                return;
                            }
                            try {
                                webView.setLayerType(View.LAYER_TYPE_HARDWARE, null);
                            } catch (Throwable ignored) {
                            }
                            playHlsWithExoPlayer(finalM3u8Url);
                        });
                    }
                }
                return null;
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                super.onReceivedError(view, request, error);
                if (request != null && request.isForMainFrame() && !exoPlayerActive) {
                    String msg = "NET_ERR: " + error.getErrorCode() + " " + error.getDescription()
                            + " URL=" + request.getUrl();
                    Log.e(TAG, msg);
                    updateDebugPanel("MAIN_FRAME_ERROR", "网络加载失败 (" + error.getErrorCode() + ")");
                }
            }

            @Override
            public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse errorResponse) {
                super.onReceivedHttpError(view, request, errorResponse);
                if (request == null || request.getUrl() == null || errorResponse == null) return;
                String url = request.getUrl().toString();
                int code = errorResponse.getStatusCode();
                boolean key = url.contains("liveplayer") || url.contains("h5_live_index")
                        || url.contains("hls2p") || url.contains("getstream") || url.contains("m3u8")
                        || url.contains("vdn") || url.contains("api/timestamp");
                if (request.isForMainFrame() || (key && code >= 400)) {
                    Log.w(TAG, "HTTP " + code + " for " + shortenUrl(url));
                }
            }
        });
        removeXRequestedWithHeader(webView);
    }

    /**
     * 反射 + 公开 API 双路径移除 WebView 的 X-Requested-With Header（best-effort）。
     */
    @SuppressLint({"PrivateApi", "SoonBlockedPrivateApi"})
    private static void removeXRequestedWithHeader(WebView webView) {
        if (webView == null) return;
        try {
            Class<?> wc = Class.forName("android.webkit.WebSettings");
            java.lang.reflect.Method setRwh = wc.getDeclaredMethod("setRequestedWithHeader", String.class);
            setRwh.setAccessible(true);
            setRwh.invoke(webView.getSettings(), "");
            Log.i(TAG, "setRequestedWithHeader('') via WebSettings -> OK");
        } catch (Throwable t) {
            Log.d(TAG, "WebSettings.setRequestedWithHeader 不可用, 走反射兜底");
        }
        try {
            java.lang.reflect.Field fProvider = WebView.class.getDeclaredField("mProvider");
            fProvider.setAccessible(true);
            Object provider = fProvider.get(webView);
            if (provider == null) return;
            Object awContents = null;
            for (java.lang.reflect.Field f : provider.getClass().getDeclaredFields()) {
                if (f.getType().getName().contains("AwContents")) {
                    f.setAccessible(true);
                    awContents = f.get(provider);
                    break;
                }
            }
            if (awContents == null) return;
            Class<?> awcCls = awContents.getClass();
            boolean cleared = false;
            for (String fname : new String[]{"mRequestedWithHeader", "requested_with_header_", "mRequestedWith", "requested_with"}) {
                try {
                    java.lang.reflect.Field f = awcCls.getDeclaredField(fname);
                    f.setAccessible(true);
                    f.set(awContents, "");
                    cleared = true;
                    Log.i(TAG, "反射清 AwContents." + fname + " -> OK");
                } catch (Throwable ignored) {
                }
            }
            if (!cleared) {
                for (java.lang.reflect.Field f : awcCls.getDeclaredFields()) {
                    if (f.getType().getName().contains("AwBrowserContext")) {
                        f.setAccessible(true);
                        Object ctx = f.get(awContents);
                        if (ctx != null) {
                            for (String fname : new String[]{"mRequestedWithHeader", "requested_with_header_", "mRequestedWith"}) {
                                try {
                                    java.lang.reflect.Field f2 = ctx.getClass().getDeclaredField(fname);
                                    f2.setAccessible(true);
                                    f2.set(ctx, "");
                                    cleared = true;
                                    Log.i(TAG, "反射清 AwBrowserContext." + fname + " -> OK");
                                    break;
                                } catch (Throwable ignored) {
                                }
                            }
                        }
                        break;
                    }
                }
            }
        } catch (Throwable t) {
            Log.d(TAG, "反射移除 X-Requested-With 跳过: " + t.getMessage());
        }
    }

    private static boolean isKnownHarmlessError(String msg) {
        if (msg == null) return true;
        String m = msg.toLowerCase(Locale.ROOT);
        if (m.contains("aegis")) return true;
        if (m.contains("cctv5-trace")) return true;
        if (m.contains("bdns") || m.contains("bdydns")) return true;
        return false;
    }

    /**
     * Hook document.write：
     * - 把跨站 <script> 提取为 createElement('script') 异步插入，绕过 Chromium 2G Intervention；
     * - 文档仍在解析阶段 (readyState === 'loading') 时，保留非 script 的普通 HTML 交给原生 write，
     *   避免误丢页面写入的播放器容器或样式标签；文档解析完成后则安全丢弃非 script 内容。
     */
    private void injectDocumentWritePatch(WebView view) {
        String js =
                "(function(){" +
                "  if(window.__cctvDwPatched)return;" +
                "  window.__cctvDwPatched=true;" +
                "  var origWrite=document.write?document.write.bind(document):null;" +
                "  var origWriteln=document.writeln?document.writeln.bind(document):null;" +
                "  function extractScripts(html){" +
                "    if(!html||typeof html!=='string')return {scripts:[],rest:''};" +
                "    var out=[];" +
                "    var re=/<script([^>]*)>([\\s\\S]*?)<\\/script>/gi;" +
                "    var m;" +
                "    while((m=re.exec(html))!==null){" +
                "      var attrs=m[1]||'';" +
                "      var body=m[2]||'';" +
                "      var srcM=attrs.match(/src\\s*=\\s*['\\\"]([^'\\\"]+)['\\\"]/i);" +
                "      var asyncM=attrs.match(/async/i);" +
                "      var deferM=attrs.match(/defer/i);" +
                "      out.push({src:srcM?srcM[1]:'',inline:body,async:!!asyncM,defer:!!deferM});" +
                "    }" +
                "    var rest=html.replace(re,'');" +
                "    return {scripts:out,rest:rest};" +
                "  }" +
                "  function insertScript(s){" +
                "    try{" +
                "      var el=document.createElement('script');" +
                "      if(s.src){el.src=s.src;el.async=s.async||s.defer||true;}" +
                "      else if(s.inline){el.text=s.inline;}" +
                "      else{return;}" +
                "      var p=document.currentScript&&document.currentScript.parentNode;" +
                "      p=p||document.head||document.documentElement;" +
                "      p.appendChild(el);" +
                "    }catch(e){console.log('[CCTV-DW] insert err: '+e.message);}" +
                "  }" +
                "  function handleWrite(htmlStr,isLn){" +
                "    var parsed=extractScripts(htmlStr);" +
                "    if(parsed.rest&&document.readyState==='loading'){" +
                "      try{if(isLn&&origWriteln)origWriteln(parsed.rest);else if(origWrite)origWrite(parsed.rest);}catch(e){}" +
                "    }" +
                "    for(var i=0;i<parsed.scripts.length;i++){insertScript(parsed.scripts[i]);}" +
                "  }" +
                "  document.write=function(){var s='';for(var i=0;i<arguments.length;i++)s+=arguments[i];handleWrite(s,false);};" +
                "  document.writeln=function(){var s='';for(var i=0;i<arguments.length;i++)s+=arguments[i];handleWrite(s,true);};" +
                "})()";
        view.evaluateJavascript(js, null);
    }

    /**
     * Hook XMLHttpRequest / fetch，在主线程捕获 VDN API 响应中的 m3u8 URL。
     */
    private void injectM3u8Capture(WebView view) {
        String js =
                "(function(){" +
                "  if(window.__cctvM3u8Hook)return;" +
                "  window.__cctvM3u8Hook=true;" +
                "  window.__cctvM3u8Url=null;" +
                "  var origOpen=XMLHttpRequest.prototype.open;" +
                "  var origSend=XMLHttpRequest.prototype.send;" +
                "  XMLHttpRequest.prototype.open=function(method,url){" +
                "    this.__cctvReqUrl=url||'';" +
                "    return origOpen.apply(this,arguments);" +
                "  };" +
                "  XMLHttpRequest.prototype.send=function(){" +
                "    var self=this;" +
                "    var reqUrl=self.__cctvReqUrl||'';" +
                "    if(reqUrl.indexOf('.m3u8')>=0&&!window.__cctvM3u8Url){" +
                "      window.__cctvM3u8Url=reqUrl;" +
                "      console.log('[CCTV-M3U8] captured from XHR: '+reqUrl);" +
                "    }" +
                "    if(reqUrl.indexOf('vdn/live')>=0||reqUrl.indexOf('getstream')>=0){" +
                "      var origRSC=self.onreadystatechange;" +
                "      self.onreadystatechange=function(){" +
                "        if(self.readyState===4&&self.responseText&&!window.__cctvM3u8Url){" +
                "          try{" +
                "            var m=self.responseText.match(/https?:\\/\\/[^\\s\"'<>]+\\.m3u8[^\\s\"'<>]*/);" +
                "            if(m){" +
                "              window.__cctvM3u8Url=m[0];" +
                "              console.log('[CCTV-M3U8] captured from VDN API: '+m[0]);" +
                "            }" +
                "          }catch(e){}" +
                "        }" +
                "        if(origRSC)return origRSC.apply(self,arguments);" +
                "      };" +
                "    }" +
                "    return origSend.apply(this,arguments);" +
                "  };" +
                "  if(window.fetch){" +
                "    var origFetch=window.fetch;" +
                "    window.fetch=function(input,init){" +
                "      var url=typeof input==='string'?input:(input&&input.url||'');" +
                "      if(url.indexOf('.m3u8')>=0&&!window.__cctvM3u8Url){" +
                "        window.__cctvM3u8Url=url;" +
                "        console.log('[CCTV-M3U8] captured from fetch: '+url);" +
                "      }" +
                "      return origFetch.apply(this,arguments);" +
                "    };" +
                "  }" +
                "})()";
        view.evaluateJavascript(js, null);
    }

    /**
     * 注入强力全屏 CSS，隐藏导航/侧栏/广告/水印/封面按钮，兼容 CCTV、广西台 AliPlayer 与央视频。
     */
    private void injectFastLoading(WebView view) {
        String js =
                "(function(){" +
                "  if(window.__cctvFastLoadingInjected)return;" +
                "  window.__cctvFastLoadingInjected=true;" +
                YSH_HELPERS_JS +
                "  var css=" +
                "    'html,body{width:100%!important;height:100%!important;margin:0!important;padding:0!important;background:#000!important;overflow:hidden!important}'+" +
                "    '.jiemuguanwang18950_zhibo_ind01,.zhibo19629_ind01,.playingVideo{width:100vw!important;height:100vh!important;margin:0!important;padding:0!important;position:absolute!important;left:0!important;top:0!important}'+" +
                "    '.video_left,.video_right_main,.video_flash,.video_box,#player,#player_container,#live_player{width:100vw!important;height:100vh!important;margin:0!important;padding:0!important;position:absolute!important;left:0!important;top:0!important;background:#000!important;border:0!important}'+" +
                "    '#J_prismPlayer,#prismPlayer,#live_prismPlayer,.prism-player,#DivVideo,#player .player-container,#player .coordinator,#dhc-canvas{width:100vw!important;height:100vh!important;margin:0!important;padding:0!important;position:fixed!important;left:0!important;top:0!important;background:#000!important;border:0!important;overflow:visible!important}'+" +
                "    '#dhc-canvas canvas{position:fixed!important;display:block!important;visibility:visible!important;opacity:1!important;left:0!important;top:0!important;width:100vw!important;height:100vh!important;z-index:2147483647!important;object-fit:contain!important;background:#000!important}'+" +
                "    '#play-box,#videoBox,#playBox,.player-wrap,.live-wrap{width:100vw!important;height:100vh!important;margin:0!important;padding:0!important;position:absolute!important;left:0!important;top:0!important;background:#000!important}'+" +
                "    '#app .container,#app .y-full,#app .y-full-control,#app .y-full-control-btn{width:100vw!important;height:100vh!important;margin:0!important;padding:0!important;position:absolute!important;left:0!important;top:0!important;background:#000!important;border:0!important}'+" +
                "    '.tv-home,.tv,.tv-main,.tv-main-con,.tv-main-con-l,.tv-main-con-l-vid,.tv-home-list,.comPadding,#app,'+" +
                "    '[id^=vodbox],.c-container,.img,.video-con,'+" +
                "    '.video-js,.vjs-fluid,.vjs-big-play-centered,'+" +
                "    'video[id^=myvideo]{width:100vw!important;height:100vh!important;margin:0!important;padding:0!important;position:absolute!important;left:0!important;top:0!important;background:#000!important;border:0!important}'+" +
                "    '#cmgPlayer,.CMGPlayer,#cmg_player,.cmg-player-wrap,.cmgplayer-wrap,.ysp-player,.yspPlayer,.tv-player-wrap,.tv-player-container,.player-main-wrap,.ysp-player-wrap,.ysp-player-box,.txp_container,.txp_video_container{width:100vw!important;height:100vh!important;margin:0!important;padding:0!important;position:absolute!important;left:0!important;top:0!important;background:#000!important;border:0!important}'+" +
                "    'iframe{display:none!important}'+" +
                "    'video,#h5player_player,video[id^=myvideo]{position:fixed!important;display:block!important;visibility:visible!important;opacity:1!important;width:100vw!important;height:100vh!important;min-width:100vw!important;min-height:100vh!important;left:0!important;top:0!important;z-index:999999!important;object-fit:contain!important;background:#000!important;transform:translateZ(0)!important;backface-visibility:hidden!important}'+" +
                "    '.vjs-big-play-button,.vjs-poster,.vjs-control-bar,.vjs-text-track-display,.vjs-error-display,.vjs-loading-spinner,.vjs-modal-dialog{display:none!important;opacity:0!important;visibility:hidden!important}'+" +
                "    '#player,#player_container,.video_box,.video_flash,.video_left,#J_prismPlayer,#prismPlayer,.prism-player,#cmgPlayer,.CMGPlayer,.ysp-player,.tv-player-wrap,.player-main-wrap,.txp_container,.tv,.tv-main,.tv-main-con,.tv-main-con-l,.tv-main-con-l-vid,[id^=vodbox],.video-con,.video-js{overflow:visible!important;width:100vw!important;height:100vh!important}'+" +
                "    '.video_right,.video_btnBar,.bg_top_h_tile,.bg_top_owner,.bg_bottom_h_tile,header,footer,nav,.vspace,.column_wrapper,.nav,.topbar,.sitemap,.shares,'+" +
                "    '.prism-controlbar,.prism-big-play-btn,.prism-cover,.prism-watermark,.prism-live-tip,.prism-info-panel,.prism-fullscreen-btn,'+" +
                "    '.header,.Header,.Gxntv_nav,.Gxntv_footer,.Live_list,.Live_box .info,#flashContent,.control-bar,.prompter,.channel-list,.channel-detail,.program-list,.live-info,.share-bar,.page-header,.page-footer,.breadcrumb,'+" +
                "    '.m-navbar,.m-footer,.m-live-detail,.m-program-guide,.m-live-side,.gxtv-header,.gxtv-footer,.m-side-share,'+" +
                "    '.ysp-header,.ysp-footer,.ysp-login,.ysp-download,.ysp-related,.ysp-program,.ysp-side-nav,.ysp-detail,.ysp-epg,.ysp-recommend,'+" +
                "    '.app-download-btn,.follow-btn,.attention-btn,.login-bar,.share-box,.recommend-list,.comment-box,.bottom-copyright,'+" +
                "    '.txp_layer_bottom,.txp_top_title,.txp_vip_tip,.txp_mini_tip,.txp_btn,.txp_right_menu,'+" +
                "    '.ysp-top,.top-wrapper,.header-top,.nav-header,.ysp-tabs,.channel-tabs,.category-tabs,.tv-tabs,'+" +
                "    '.ysp-sidebar-left,.left-sidebar,.side-bar-left,.ysp-side-nav-left,.side-nav,.tv-side,.channels-side,.channel-wrap,.channel-panel,.channels-panel,.ysp-channels,.channel-bar,.tv-channels,.ysp-channel-nav,.channelListWrapper,'+" +
                "    '.program-guide-bar,.program-grid,.program-schedule,.ysp-program-guide,.tv-epg,.ysp-schedule,.tv-programs,.epg-tabs,.tv-date-tabs,.program-date-bar,.date-tab,.epg-header,.epg-nav,.epg-wrap,.ysp-program-date,.date-tabs,.tabs-days,'+" +
                "    '.ysp-sidebar-right,.right-sidebar,.side-bar-right,.ysp-side-nav-right,.side-right,.recommend-panel,.right-panel,.ysp-recommend-wrap,.tv-right-side,'+" +
                "    '.ysp-app-download,.open-app-btn,.download-app-btn,.app-open-btn,.ysp-live-title,.live-title,.tv-live-info,.ysp-live-meta,.live-info-bar,.meta-bar,'+" +
                "    '.layout-left,.layout-right,.layout-main-left,.layout-main-right,.ysp-layout-left,.ysp-layout-right,.left-panel,'+" +
                "    '.ysp-control,.player-controls,.ysp-bottom-bar,.ysp-player-bar,.control-bar-container,'+" +
                "    '.ysp-logo,.logo-box,.logo-wrap,.search-box,.search-bar,.search-wrap,.user-area,.user-center,.user-profile,.header-logo-wrap,'+" +
                "    '.header-b,.header-b-l,.header-b-m,.header-b-r,.tv-home-list,.searchMinHeight,'+" +
                "    '.tv-main-con-r,.tv-right-con,.right-side-wrap,.tv-aside,.tv-right,'+" +
                "    '.channel-scroll,.channel-tabs-wrapper,.channel-nav-wrap,.channel-nav,'+" +
                "    '.live-tip,.copyright-bar,.footer-bar,.top-banner,.bottom-banner,.app-promo,'+" +
                "    '#YSP_HEADER,#YSP_FOOTER,#ysp_download,#ysp_login,#ysp_attention,#ysp_share,#ysp_program,#ysp_related,#ysp_recommend,'+" +
                "    '#open-ysp-app,#ysp-open-app,#ysp-side-nav-left,#ysp-side-nav-right,#ysp-channel-list,#ysp-program-guide,'+" +
                "    '#ysp-download-app,#ysp-app-download,#ysp-live-title,#ysp-top-bar,#ysp-nav,#ysp-logo,#ysp-search,#ysp-user{display:none!important}';" +
                "  function applyCss(){" +
                "    if(document.getElementById('cctv-tv-style'))return;" +
                "    var s=document.createElement('style');" +
                "    s.id='cctv-tv-style';" +
                "    s.textContent=css;" +
                "    (document.head||document.documentElement).appendChild(s);" +
                "  }" +
                "  function FastLoading(){" +
                "    applyCss();" +
                "    if(window.__ysh){window.__ysh.lockScroll();window.__ysh.fakeClickPlay();window.__ysh.forceVisibleDetach();}" +
                "    if(window.__cctvFlStart===undefined)window.__cctvFlStart=Date.now();" +
                "    if(Date.now()-window.__cctvFlStart<30000)setTimeout(FastLoading,200);" +
                "  }" +
                "  if(document.readyState==='complete'||document.readyState==='interactive'){" +
                "    FastLoading();" +
                "  }else{" +
                "    document.addEventListener('DOMContentLoaded',FastLoading);" +
                "  }" +
                "})()";
        view.evaluateJavascript(js, null);
    }

    /**
     * 自动全屏与自动播放轮询（300ms x 100 次 = 30 秒）。
     * 每次调用前先清理旧 timer，避免 onPageStarted 与 onPageFinished 叠加两套轮询。
     */
    private void injectAutoFullscreen(WebView view) {
        String js =
                "(function(){" +
                YSH_HELPERS_JS +
                "  if(window.__cctvAutoFsTimer){clearTimeout(window.__cctvAutoFsTimer);window.__cctvAutoFsTimer=null;}" +
                "  function ForceFullscreen(){" +
                "    if(window.__ysh){window.__ysh.lockScroll();window.__ysh.fakeClickPlay();window.__ysh.forceVisibleDetach();}" +
                "    var v=document.querySelector('video[id^=myvideo]')" +
                "       || document.querySelector('.video-js video')" +
                "       || document.querySelector('video.video-js')" +
                "       || document.getElementById('h5player_player')" +
                "       || document.querySelector('video');" +
                "    try{" +
                "      if(window.videojs&&v&&v.id){" +
                "        var vp=window.videojs.getPlayer&&window.videojs.getPlayer(v.id);" +
                "        if(vp){v.__cctvVjsPlayer=vp;}" +
                "      }" +
                "    }catch(e){}" +
                "    if(v){" +
                "      try{v.volume=1;}catch(e){}" +
                "      try{" +
                "        if(v.paused&&!v.__cctvAutoplayStarted){" +
                "          v.__cctvAutoplayStarted=true;" +
                "          v.muted=true;" +
                "          var pp=v.__cctvVjsPlayer?v.__cctvVjsPlayer.play():v.play();" +
                "          var p2=(pp&&pp.then)?pp:Promise.resolve();" +
                "          p2.then(function(){" +
                "            setTimeout(function(){" +
                "              try{v.muted=false;}catch(e){}" +
                "              if(v.__cctvVjsPlayer){try{v.__cctvVjsPlayer.muted(false);}catch(e){}}" +
                "            },2000);" +
                "            try{if(v.webkitRequestFullscreen&&!v.__cctvFsRequested){v.__cctvFsRequested=true;var fr=v.webkitRequestFullscreen();if(fr&&fr.catch)fr.catch(function(){});}}catch(e){}" +
                "          }).catch(function(){" +
                "            v.__cctvAutoplayStarted=false;" +
                "            var b=document.querySelector('.vjs-big-play-button');" +
                "            if(b){try{b.click();}catch(e2){}}" +
                "          });" +
                "        }" +
                "      }catch(e){}" +
                "      try{if(!v.paused&&v.webkitRequestFullscreen&&!v.__cctvFsRequested){v.__cctvFsRequested=true;var fr2=v.webkitRequestFullscreen();if(fr2&&fr2.catch)fr2.catch(function(){});}}catch(e){}" +
                "      v.style.position='fixed';" +
                "      v.style.display='block';" +
                "      v.style.visibility='visible';" +
                "      v.style.opacity='1';" +
                "      v.style.left='0';" +
                "      v.style.top='0';" +
                "      v.style.width='100vw';" +
                "      v.style.height='100vh';" +
                "      v.style.minWidth='100vw';" +
                "      v.style.minHeight='100vh';" +
                "      v.style.zIndex='999999';" +
                "      v.style.objectFit='contain';" +
                "      v.style.background='#000';" +
                "    }" +
                "    var p=document.getElementById('player');" +
                "    if(p){" +
                "      p.style.setProperty('display','block','important');" +
                "      p.style.position='fixed';p.style.left='0';p.style.top='0';" +
                "      p.style.width='100vw';p.style.height='100vh';" +
                "      p.style.zIndex='999998';p.style.background='#000';" +
                "    }" +
                "    var dhcCanvas=document.querySelector('#dhc-canvas canvas');" +
                "    if(dhcCanvas){" +
                "      dhcCanvas.style.setProperty('position','fixed','important');" +
                "      dhcCanvas.style.setProperty('display','block','important');" +
                "      dhcCanvas.style.setProperty('visibility','visible','important');" +
                "      dhcCanvas.style.setProperty('opacity','1','important');" +
                "      dhcCanvas.style.setProperty('left','0','important');" +
                "      dhcCanvas.style.setProperty('top','0','important');" +
                "      dhcCanvas.style.setProperty('width','100vw','important');" +
                "      dhcCanvas.style.setProperty('height','100vh','important');" +
                "      dhcCanvas.style.setProperty('z-index','2147483647','important');" +
                "      dhcCanvas.style.setProperty('object-fit','contain','important');" +
                "      dhcCanvas.style.setProperty('background','#000','important');" +
                "      var fc=document.getElementById('flashContent');if(fc)fc.style.display='none';" +
                "      var gxtvDecor=document.querySelectorAll('.Header,.Gxntv_nav,.Gxntv_footer,.Live_list,.Live_box .info,#player .control-bar,#player .prompter');" +
                "      for(var gi=0;gi<gxtvDecor.length;gi++){gxtvDecor[gi].style.display='none';}" +
                "    }" +
                "    var yshContainers=document.querySelectorAll('.tv,.tv-main,.tv-main-con,.tv-main-con-l,.tv-main-con-l-vid,[id^=vodbox],.video-con,.video-js,.vjs-tech,.vjs-fluid');" +
                "    for(var yi=0;yi<yshContainers.length;yi++){" +
                "      var yc=yshContainers[yi];" +
                "      yc.style.position='absolute';yc.style.left='0';yc.style.top='0';" +
                "      yc.style.width='100vw';yc.style.height='100vh';" +
                "      yc.style.zIndex='999998';yc.style.background='#000';" +
                "      yc.style.margin='0';yc.style.padding='0';yc.style.overflow='visible';" +
                "    }" +
                "    var vjsDecor=document.querySelectorAll('.vjs-big-play-button,.vjs-poster,.vjs-control-bar,.vjs-loading-spinner,.vjs-error-display,.vjs-modal-dialog,.vjs-text-track-display,.vjs-title-bar');" +
                "    for(var vj=0;vj<vjsDecor.length;vj++){var d=vjsDecor[vj];d.style.display='none';d.style.visibility='hidden';d.style.opacity='0';}" +
                "    var aliContainers=document.querySelectorAll('#J_prismPlayer,#prismPlayer,#live_prismPlayer,#play-box,#videoBox,#playBox');" +
                "    for(var ai=0;ai<aliContainers.length;ai++){" +
                "      var ap=aliContainers[ai];" +
                "      ap.style.position='fixed';ap.style.left='0';ap.style.top='0';" +
                "      ap.style.width='100vw';ap.style.height='100vh';" +
                "      ap.style.zIndex='999998';ap.style.background='#000';" +
                "      ap.style.margin='0';ap.style.padding='0';" +
                "    }" +
                "    var prismDecor=document.querySelectorAll('.prism-controlbar,.prism-big-play-btn,.prism-cover,.prism-watermark,.prism-live-tip,.prism-info-panel,.prism-fullscreen-btn');" +
                "    for(var pi=0;pi<prismDecor.length;pi++){prismDecor[pi].style.display='none';}" +
                "    var yspDecor=document.querySelectorAll(" +
                "      '.ysp-header,.ysp-footer,.ysp-login,.ysp-download,.ysp-related,.ysp-program,.ysp-side-nav,.ysp-detail,.ysp-epg,.ysp-recommend,'+" +
                "      '.app-download-btn,.follow-btn,.attention-btn,.login-bar,.share-box,.program-list,.recommend-list,.comment-box,.bottom-copyright,'+" +
                "      '.txp_layer_bottom,.txp_top_title,.txp_vip_tip,.txp_mini_tip,.txp_btn,.txp_right_menu,'+" +
                "      '.header-b,.header-b-l,.header-b-m,.header-b-r,.tv-home-list,.searchMinHeight,'+" +
                "      '.tv-main-con-r,.tv-right-con,.right-side-wrap,.tv-aside,.tv-right,'+" +
                "      '.channel-scroll,.channel-tabs-wrapper,.channel-nav-wrap,.channel-nav,'+" +
                "      '.live-tip,.copyright-bar,.footer-bar,.top-banner,.bottom-banner,.app-promo,'+" +
                "      '#YSP_HEADER,#YSP_FOOTER,#ysp_download,#ysp_login,#ysp_attention,#ysp_share,#ysp_program,#ysp_related,#ysp_recommend');" +
                "    for(var di=0;di<yspDecor.length;di++){yspDecor[di].style.display='none';}" +
                "    var ifs=document.querySelectorAll('iframe');" +
                "    for(var fi=0;fi<ifs.length;fi++){ifs[fi].style.display='none';}" +
                "    var mediaEl=v||dhcCanvas;" +
                "    if(mediaEl){" +
                "      var node=mediaEl.parentNode;" +
                "      while(node&&node!==document.body&&node!==document.documentElement){" +
                "        node.style.overflow='visible';" +
                "        node.style.width='100vw';" +
                "        node.style.height='100vh';" +
                "        node=node.parentNode;" +
                "      }" +
                "      var all=document.querySelectorAll('*');" +
                "      for(var zi=0;zi<all.length;zi++){" +
                "        var el=all[zi];" +
                "        if(el===mediaEl||el.contains(mediaEl)||mediaEl.contains(el)||el.id==='player'||el.id==='dhc-canvas')continue;" +
                "        var z=parseInt(window.getComputedStyle(el).zIndex)||0;" +
                "        if(z>=999990){el.style.display='none';}" +
                "      }" +
                "    }" +
                "  }" +
                "  ForceFullscreen();" +
                "  var count=0;" +
                "  function loop(){" +
                "    ForceFullscreen();" +
                "    count++;" +
                "    if(count<100){window.__cctvAutoFsTimer=setTimeout(loop,300);}else{window.__cctvAutoFsTimer=null;}" +
                "  }" +
                "  window.__cctvAutoFsTimer=setTimeout(loop,300);" +
                "})()";
        view.evaluateJavascript(js, null);
    }

    /**
     * hls.js 兜底播放器（含 avc1.64XXXX -> avc1.640028 codec 修正）。
     */
    private void injectHlsPlayer(String m3u8Url) {
        Log.i(TAG, "注入 hls.js 播放器, m3u8=" + m3u8Url);
        String safeUrl = m3u8Url.replace("\\", "\\\\").replace("'", "\\'").replace("\n", "").replace("\r", "");
        String js =
                "(function(){" +
                "  if(window.__cctvHlsPlayer)return;" +
                "  window.__cctvHlsPlayer=true;" +
                "  var m3u8Url='" + safeUrl + "';" +
                "  if(!window.__cctvCodecFixed&&window.MediaSource&&MediaSource.prototype&&MediaSource.prototype.addSourceBuffer){" +
                "    window.__cctvCodecFixed=true;" +
                "    var origASB=MediaSource.prototype.addSourceBuffer;" +
                "    MediaSource.prototype.addSourceBuffer=function(type){" +
                "      var fixed=type.replace(/avc1\\.64[0-9a-fA-F]{4}/g,'avc1.640028');" +
                "      if(fixed!==type)console.log('[CCTV-HLS] codec fix: '+type+' -> '+fixed);" +
                "      return origASB.call(this,fixed);" +
                "    };" +
                "  }" +
                "  var allVideos=document.getElementsByTagName('video');" +
                "  for(var i=0;i<allVideos.length;i++){" +
                "    var ov=allVideos[i];" +
                "    if(ov.id==='cctv-hls-player')continue;" +
                "    try{ov.pause();ov.muted=true;ov.volume=0;}catch(e){}" +
                "    ov.style.display='none';" +
                "  }" +
                "  try{if(typeof playerObj!=='undefined'&&playerObj){if(playerObj.stop)playerObj.stop();if(playerObj.destroy)playerObj.destroy();}}catch(e){}" +
                "  try{if(typeof cntvPlayer!=='undefined'&&cntvPlayer){if(cntvPlayer.stop)cntvPlayer.stop();if(cntvPlayer.destroy)cntvPlayer.destroy();}}catch(e){}" +
                "  var video=document.createElement('video');" +
                "  video.id='cctv-hls-player';" +
                "  video.style.cssText='position:fixed;left:0;top:0;width:100vw;height:100vh;z-index:999999;object-fit:contain;background:#000;';" +
                "  video.autoplay=true;" +
                "  video.playsInline=true;" +
                "  document.body.appendChild(video);" +
                "  video.addEventListener('playing',function(){console.log('[CCTV-HLS] PLAYING');});" +
                "  video.addEventListener('error',function(){console.log('[CCTV-HLS] VIDEO_ERR code='+(video.error?video.error.code:'unknown'));});" +
                "  var script=document.createElement('script');" +
                "  script.src='https://cdn.jsdelivr.net/npm/hls.js@1.5.15/dist/hls.min.js';" +
                "  script.onload=function(){" +
                "    console.log('[CCTV-HLS] hls.js loaded');" +
                "    if(!window.Hls||!Hls.isSupported()){" +
                "      console.log('[CCTV-HLS] MSE not supported, try native');" +
                "      video.src=m3u8Url;video.play();return;" +
                "    }" +
                "    var hls=new Hls({enableWorker:false,lowLatencyMode:true});" +
                "    hls.loadSource(m3u8Url);" +
                "    hls.attachMedia(video);" +
                "    hls.on(Hls.Events.MANIFEST_PARSED,function(){" +
                "      console.log('[CCTV-HLS] MANIFEST_PARSED');" +
                "      video.play();" +
                "    });" +
                "    hls.on(Hls.Events.ERROR,function(e,data){" +
                "      if(data&&data.fatal)console.log('[CCTV-HLS] FATAL: '+data.type+' '+data.details);" +
                "    });" +
                "  };" +
                "  script.onerror=function(){" +
                "    console.log('[CCTV-HLS] jsdelivr failed, try unpkg');" +
                "    var s2=document.createElement('script');" +
                "    s2.src='https://unpkg.com/hls.js@1.5.15/dist/hls.min.js';" +
                "    s2.onload=script.onload;" +
                "    s2.onerror=function(){" +
                "      console.log('[CCTV-HLS] unpkg also failed, try native');" +
                "      video.src=m3u8Url;video.play();" +
                "    };" +
                "    document.head.appendChild(s2);" +
                "  };" +
                "  document.head.appendChild(script);" +
                "})()";
        webView.evaluateJavascript(js, null);
    }

    /**
     * 按频道列表顺序相对切台（delta = +1 下一台，-1 上一台）。
     */
    private void switchRelativeChannel(int delta) {
        if (sortedChannelIndices == null || sortedChannelIndices.isEmpty()) {
            loadChannel(channelIndex + delta);
            return;
        }
        int curPos = sortedChannelIndices.indexOf(channelIndex);
        if (curPos < 0) curPos = 0;
        int count = sortedChannelIndices.size();
        int nextPos = ((curPos + delta) % count + count) % count;
        loadChannel(sortedChannelIndices.get(nextPos));
    }

    private void loadChannel(int requestedIndex) {
        handler.removeCallbacksAndMessages(null);
        progressHint.setVisibility(View.GONE);
        if (channelListVisible) hideChannelList();
        if (numberInputHint.getVisibility() == View.VISIBLE) {
            numberInputHint.setVisibility(View.GONE);
            pendingNumber.setLength(0);
        }
        loadGeneration++;
        capturedM3u8Url = null;
        hlsPlayerInjected = false;
        exitCustomFullscreen();

        int count = ChannelCatalog.CHANNELS.size();
        channelIndex = ((requestedIndex % count) + count) % count;
        Channel channel = ChannelCatalog.CHANNELS.get(channelIndex);
        expectedOfficialUrl = channel.officialUrl;

        final boolean useDesktop = needsDesktopUA(channel.officialUrl);
        currentUseExoOnM3u8 = needsExoPlayerOnM3u8(channel.officialUrl);
        releaseExoPlayer();

        try {
            webView.stopLoading();
            webView.setVisibility(View.VISIBLE);
            webView.setLayerType(View.LAYER_TYPE_HARDWARE, null);
            webView.requestLayout();
            webView.invalidate();
        } catch (Throwable ignored) {
        }

        Log.i(TAG, "loadChannel[" + channelIndex + "] " + channel.name
                + " | UA=" + (useDesktop ? "DESKTOP" : "MOBILE") + " | url=" + channel.officialUrl);
        webView.getSettings().setUserAgentString(useDesktop ? DESKTOP_UA : null);
        if (useDesktop) {
            loadYangshipinWithHeaders(channel.officialUrl);
        } else {
            webView.loadUrl(channel.officialUrl);
        }
        showChannelHint(channel.name);
        scheduleWhiteScreenCheck();
    }

    private void loadYangshipinWithHeaders(String url) {
        Map<String, String> headers = new HashMap<>();
        headers.put("X-Requested-With", "");
        headers.put("Referer", "https://www.yangshipin.cn/");
        headers.put("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8,application/signed-exchange;v=b3;q=0.7");
        headers.put("Accept-Language", "zh-CN,zh;q=0.9,en-US;q=0.8,en;q=0.7");
        headers.put("Cache-Control", "max-age=0");
        headers.put("Sec-Fetch-Dest", "document");
        headers.put("Sec-Fetch-Mode", "navigate");
        headers.put("Sec-Fetch-Site", "same-origin");
        headers.put("Sec-Fetch-User", "?1");
        headers.put("Upgrade-Insecure-Requests", "1");
        Log.i(TAG, "loadYangshipinWithHeaders -> " + url);
        webView.loadUrl(url, headers);
    }

    private static boolean isMobileYangshipinDomain(String url) {
        if (url == null) return false;
        try {
            String host = new URI(url).getHost();
            if (host == null) return url.contains("m.yangshipin");
            String lc = host.toLowerCase(Locale.ROOT);
            if (lc.equals("m.yangshipin.cn") || lc.endsWith(".m.yangshipin.cn")) return true;
            if (lc.equals("ydh5.yangshipin.cn") || lc.endsWith(".ydh5.yangshipin.cn")) return true;
            return false;
        } catch (Exception e) {
            return url.contains("m.yangshipin");
        }
    }

    private void showChannelHint(String channelName) {
        channelHint.removeCallbacks(hideChannelHint);
        channelHint.setText(channelName);
        channelHint.setVisibility(View.VISIBLE);
        channelHint.postDelayed(hideChannelHint, CHANNEL_HINT_DURATION_MS);
    }

    private void cancelPendingChecks() {
        synchronized (pendingChecks) {
            for (ScheduledFuture<?> f : pendingChecks) {
                f.cancel(false);
            }
            pendingChecks.clear();
        }
    }

    private void scheduleWhiteScreenCheck() {
        cancelPendingChecks();
        if (isDestroyed || scheduler.isShutdown()) return;
        final int gen = loadGeneration;
        long[] delays = {5000L, 10000L, 15000L, 20000L, 30000L};
        for (long delay : delays) {
            ScheduledFuture<?> future = scheduler.schedule(() -> {
                if (isDestroyed || gen != loadGeneration || exoPlayerActive) return;
                handler.post(() -> doWhiteScreenCheck(gen, delay));
            }, delay, TimeUnit.MILLISECONDS);
            synchronized (pendingChecks) {
                pendingChecks.add(future);
            }
        }
    }

    /**
     * 解码 WebView.evaluateJavascript 返回的 JSON 字符串（去除外层双引号并还原转义符）。
     */
    private static String decodeJsString(String raw) {
        if (raw == null || "null".equals(raw)) return null;
        try {
            Object val = new JSONTokener(raw).nextValue();
            return val == null || val == org.json.JSONObject.NULL ? null : String.valueOf(val);
        } catch (Exception e) {
            if (raw.length() >= 2 && raw.startsWith("\"") && raw.endsWith("\"")) {
                return raw.substring(1, raw.length() - 1).replace("\\n", "\n").replace("\\\"", "\"");
            }
            return raw;
        }
    }

    private static String extractM3u8FromState(String state) {
        if (state == null) return null;
        int m3u8Idx = state.indexOf("M3U8=");
        if (m3u8Idx < 0) return null;
        int start = m3u8Idx + 5;
        int end = state.length();
        for (int i = start; i < state.length(); i++) {
            char c = state.charAt(i);
            if (c == '\n' || c == '\r' || c == '|' || c == '"' || c == '\'') {
                end = i;
                break;
            }
        }
        String candidate = state.substring(start, end).trim();
        return candidate.startsWith("http") ? candidate : null;
    }

    private void doWhiteScreenCheck(int gen, long elapsedMs) {
        if (isDestroyed || gen != loadGeneration || exoPlayerActive) return;
        final AtomicBoolean callbackFired = new AtomicBoolean(false);
        if (!scheduler.isShutdown()) {
            ScheduledFuture<?> timeoutFuture = scheduler.schedule(() -> {
                if (isDestroyed || gen != loadGeneration || exoPlayerActive || callbackFired.get()) return;
                handler.post(() -> {
                    if (!isDestroyed && gen == loadGeneration && !exoPlayerActive && !callbackFired.get()) {
                        Log.w(TAG, "JS_TIMEOUT_" + (elapsedMs / 1000) + "s URL=" + shortenUrl(webView.getUrl()));
                    }
                });
            }, 2, TimeUnit.SECONDS);
            synchronized (pendingChecks) {
                pendingChecks.add(timeoutFuture);
            }
        }

        String js =
                "(function(){" +
                "  var v=document.querySelector('video[id^=myvideo]')" +
                "     || document.querySelector('.video-js video')" +
                "     || document.querySelector('video.video-js')" +
                "     || document.getElementById('h5player_player')" +
                "     || document.querySelector('video');" +
                "  var m3u8=window.__cctvM3u8Url||'';" +
                "  if(v){" +
                "    var r=v.getBoundingClientRect();" +
                "    var cs=window.getComputedStyle(v);" +
                "    var diag='x='+Math.round(r.left)+' y='+Math.round(r.top)+' w='+Math.round(r.width)+' h='+Math.round(r.height)+" +
                "             ' display='+cs.display+' visibility='+cs.visibility+' opacity='+cs.opacity+" +
                "             ' zIndex='+cs.zIndex+' objectFit='+cs.objectFit+' muted='+v.muted+' paused='+v.paused+" +
                "             ' vw='+v.videoWidth+' vh='+v.videoHeight+" +
                "             ' id='+(v.id||'');" +
                "    var st=v.paused?'PAUSED':((v.videoWidth===0||v.videoHeight===0)?'BLACK_SCREEN':'PLAYING');" +
                "    return 'OK:'+st+' src='+(v.src||v.currentSrc||'none').substring(0,60)+'|M3U8='+m3u8+'|'+diag;" +
                "  }" +
                // 广西台当虹云 DHYPlayer 使用 WebGL <canvas> (#dhc-canvas canvas) 解密渲染，无 <video> 标签
                "  var dhc=document.querySelector('#dhc-canvas canvas');" +
                "  if(dhc&&dhc.width>0&&dhc.height>0){" +
                "    var cr=dhc.getBoundingClientRect();" +
                "    return 'OK:PLAYING src=dhc-webgl-canvas|M3U8='+m3u8+'|w='+Math.round(cr.width)+' h='+Math.round(cr.height)+' cw='+dhc.width+' ch='+dhc.height;" +
                "  }" +
                "  var txt=(document.body&&document.body.innerText||'').replace(/\\s+/g,' ').trim();" +
                "  var info=[];" +
                "  info.push('M3U8='+m3u8);" +
                "  info.push('已等='+" + (elapsedMs / 1000) + ");" +
                "  info.push('URL='+location.href);" +
                "  info.push('TITLE='+document.title);" +
                "  info.push('RS='+document.readyState);" +
                "  info.push('videos='+document.getElementsByTagName('video').length);" +
                "  info.push('scripts='+document.getElementsByTagName('script').length);" +
                "  info.push('WASM='+(typeof WebAssembly==='object'?'YES:'+(typeof WebAssembly):'NO')+' Worker='+(typeof Worker==='function'?'YES':'NO'));" +
                "  info.push('HLSP2P='+(typeof HLSP2P)+' createLivePlayer='+(typeof createLivePlayer));" +
                "  info.push('BODY='+txt.substring(0,120));" +
                "  return 'NO_VIDEO|'+info.join('\\n');" +
                "})()";

        webView.evaluateJavascript(js, value -> {
            callbackFired.set(true);
            if (isDestroyed || gen != loadGeneration || exoPlayerActive) return;
            String state = decodeJsString(value);
            if (state == null) {
                Log.w(TAG, "JS_NULL_RETURN_" + (elapsedMs / 1000) + "s");
                return;
            }
            if (capturedM3u8Url == null) {
                String jsM3u8 = extractM3u8FromState(state);
                if (jsM3u8 != null) {
                    capturedM3u8Url = jsM3u8;
                    Log.i(TAG, "从 JS hook 获取到 m3u8: " + jsM3u8);
                }
            }
            if (state.startsWith("NO_VIDEO")) {
                Log.w(TAG, "=== 白屏诊断(" + elapsedMs + "ms) ===\n" + state);
                if (elapsedMs >= 10000 && capturedM3u8Url != null && !hlsPlayerInjected) {
                    hlsPlayerInjected = true;
                    injectHlsPlayer(capturedM3u8Url);
                }
            } else if (state.contains("BLACK_SCREEN")) {
                Log.w(TAG, "=== 有声音无画面(" + elapsedMs + "ms) ===\n" + state);
                if (elapsedMs >= 10000 && capturedM3u8Url != null && !hlsPlayerInjected) {
                    hlsPlayerInjected = true;
                    injectHlsPlayer(capturedM3u8Url);
                }
            } else if (state.contains("PAUSED")) {
                Log.i(TAG, "=== 视频暂停重试(" + elapsedMs + "ms) === " + state);
                webView.evaluateJavascript(
                        "(function(){" +
                        "  var v=document.querySelector('video[id^=myvideo]')" +
                        "     || document.querySelector('.video-js video')" +
                        "     || document.querySelector('video.video-js')" +
                        "     || document.getElementById('h5player_player')" +
                        "     || document.querySelector('video');" +
                        "  if(!v)return 'no_video';" +
                        "  var decor=document.querySelectorAll('.vjs-poster,.vjs-big-play-button,.vjs-control-bar,.vjs-loading-spinner,.vjs-error-display,.vjs-modal-dialog');" +
                        "  for(var i=0;i<decor.length;i++){decor[i].style.display='none';decor[i].style.visibility='hidden';decor[i].style.opacity='0';}" +
                        "  var pp=null;if(window.videojs&&v.id){try{pp=window.videojs.getPlayer(v.id);}catch(e){pp=null;}}" +
                        "  if(!v.__cctvAutoplayStarted){" +
                        "    v.__cctvAutoplayStarted=true;v.muted=true;" +
                        "    var p2=pp?pp.play():v.play();if(!(p2&&p2.then))p2=Promise.resolve();" +
                        "    p2.then(function(){" +
                        "      setTimeout(function(){try{v.muted=false;}catch(e){}if(pp){try{pp.muted(false);}catch(e2){}}},2000);" +
                        "      try{if(v.webkitRequestFullscreen&&!v.__cctvFsRequested){v.__cctvFsRequested=true;var fr=v.webkitRequestFullscreen();if(fr&&fr.catch)fr.catch(function(){});}}catch(e){}" +
                        "    }).catch(function(){" +
                        "      v.__cctvAutoplayStarted=false;" +
                        "      var b=document.querySelector('.vjs-big-play-button');if(b){try{b.click();}catch(e2){}}" +
                        "    });" +
                        "  }" +
                        "  return 'attempted_paused_retry';" +
                        "})()",
                        null);
                if (elapsedMs >= 10000 && capturedM3u8Url != null && !hlsPlayerInjected) {
                    hlsPlayerInjected = true;
                    injectHlsPlayer(capturedM3u8Url);
                }
            } else {
                Log.i(TAG, "PLAYING(" + elapsedMs + "ms): " + state);
                progressHint.setVisibility(View.GONE);
            }
        });
    }

    private static boolean isTouchInsideView(View view, MotionEvent ev) {
        if (view == null || view.getVisibility() != View.VISIBLE) return false;
        Rect rect = new Rect();
        view.getGlobalVisibleRect(rect);
        return rect.contains((int) ev.getRawX(), (int) ev.getRawY());
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (channelListVisible) {
            if (isTouchInsideView(channelListScroll, ev)) {
                // 频道列表内：交给 ScrollView 滑动和单项 OnClickListener 处理
                return super.dispatchTouchEvent(ev);
            }
            if (ev.getAction() == MotionEvent.ACTION_UP) {
                hideChannelList();
            }
            return true;
        }
        if (gestureDetector.onTouchEvent(ev)) {
            return true;
        }
        return super.dispatchTouchEvent(ev);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            if (event.getKeyCode() >= KeyEvent.KEYCODE_0 && event.getKeyCode() <= KeyEvent.KEYCODE_9) {
                int digit = event.getKeyCode() - KeyEvent.KEYCODE_0;
                handleNumberInput(digit);
                return true;
            }
            if (event.getKeyCode() == KeyEvent.KEYCODE_DPAD_CENTER
                    || event.getKeyCode() == KeyEvent.KEYCODE_ENTER) {
                if (channelListVisible) {
                    selectChannelFromList();
                } else {
                    showChannelList();
                }
                return true;
            }
            if (event.getKeyCode() == KeyEvent.KEYCODE_BACK) {
                if (channelListVisible) {
                    hideChannelList();
                    return true;
                }
                if (customFullscreenView != null) {
                    exitCustomFullscreen();
                    return true;
                }
            }
            if (event.getKeyCode() == KeyEvent.KEYCODE_DPAD_UP) {
                if (channelListVisible) {
                    selectedListIndex = Math.max(0, selectedListIndex - 1);
                    updateListHighlight();
                } else {
                    switchRelativeChannel(-1);
                }
                return true;
            }
            if (event.getKeyCode() == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (channelListVisible) {
                    selectedListIndex = Math.min(sortedChannelIndices.size() - 1, selectedListIndex + 1);
                    updateListHighlight();
                } else {
                    switchRelativeChannel(1);
                }
                return true;
            }
            if (event.getKeyCode() == KeyEvent.KEYCODE_MENU) {
                if (channelListVisible) {
                    hideChannelList();
                } else {
                    showChannelList();
                }
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    protected void onPause() {
        super.onPause();
        pausedByLifecycle = true;
        if (exoPlayerActive && exoPlayer != null) {
            try {
                exoPlayer.pause();
            } catch (Throwable ignored) {
            }
        } else if (webView != null) {
            try {
                webView.onPause();
                webView.pauseTimers();
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        enterImmersiveMode();
        if (pausedByLifecycle) {
            pausedByLifecycle = false;
            if (exoPlayerActive && exoPlayer != null) {
                try {
                    exoPlayer.play();
                } catch (Throwable ignored) {
                }
            } else if (webView != null) {
                try {
                    webView.resumeTimers();
                    webView.onResume();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) enterImmersiveMode();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        outState.putInt(SAVED_CHANNEL_INDEX, channelIndex);
        super.onSaveInstanceState(outState);
    }

    // ================= ExoPlayer 原生播放（CCTV-6 yangshipin 桌面端） =================

    private void updateExoPlayerViewAspectRatio() {
        if (exoPlayerView == null || rootContainer == null) return;
        int containerW = rootContainer.getWidth();
        int containerH = rootContainer.getHeight();
        if (containerW <= 0 || containerH <= 0) return;

        int targetW = containerW;
        int targetH = containerH;
        if (exoVideoWidth > 0 && exoVideoHeight > 0) {
            float videoRatio = (exoVideoWidth * exoPixelWidthHeightRatio) / exoVideoHeight;
            float containerRatio = (float) containerW / containerH;
            if (videoRatio > containerRatio) {
                targetW = containerW;
                targetH = Math.max(1, Math.round(containerW / videoRatio));
            } else {
                targetH = containerH;
                targetW = Math.max(1, Math.round(containerH * videoRatio));
            }
        }
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(targetW, targetH, Gravity.CENTER);
        exoPlayerView.setLayoutParams(lp);
    }

    private void playHlsWithExoPlayer(String m3u8Url) {
        if (isDestroyed || m3u8Url == null || m3u8Url.isEmpty()) return;
        if (exoPlayerActive || exoPlayer != null) return;
        if (!currentUseExoOnM3u8 || rootContainer == null) return;

        try {
            // 先置位，避免下方 loadUrl("about:blank") 触发 WebView 注入或重定向逻辑
            exoPlayerActive = true;
            cancelPendingChecks();

            // 彻底停掉 WebView 后台流，避免双倍流量与重音
            webView.stopLoading();
            webView.loadUrl("about:blank");
            webView.onPause();
            webView.setVisibility(View.GONE);
            progressHint.setVisibility(View.GONE);
            Log.i(TAG, "[EXOPLAYER_START] 切原生播放 m3u8=" + m3u8Url);

            String origin = "https://www.yangshipin.cn";
            try {
                if (expectedOfficialUrl != null) {
                    URI u = new URI(expectedOfficialUrl);
                    if (u.getScheme() != null && u.getHost() != null) {
                        origin = u.getScheme() + "://" + u.getHost();
                    }
                }
            } catch (Exception ignored) {
            }
            Map<String, String> exoHeaders = new HashMap<>();
            exoHeaders.put("Referer", origin + "/");
            exoHeaders.put("Origin", origin);
            exoHeaders.put("Accept", "*/*");
            exoHeaders.put("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8");
            DefaultHttpDataSource.Factory httpDsFactory = new DefaultHttpDataSource.Factory()
                    .setUserAgent(DESKTOP_UA)
                    .setDefaultRequestProperties(exoHeaders);
            HlsMediaSource.Factory hlsFactory = new HlsMediaSource.Factory(httpDsFactory)
                    .setAllowChunklessPreparation(true);

            exoVideoWidth = 0;
            exoVideoHeight = 0;
            exoPixelWidthHeightRatio = 1.0f;

            exoPlayer = new ExoPlayer.Builder(this).build();
            exoPlayer.setVolume(1.0f);
            exoPlayer.addListener(new Player.Listener() {
                private String stateName(int state) {
                    switch (state) {
                        case Player.STATE_IDLE: return "IDLE";
                        case Player.STATE_BUFFERING: return "BUFFERING";
                        case Player.STATE_READY: return "READY";
                        case Player.STATE_ENDED: return "ENDED";
                        default: return "UNK" + state;
                    }
                }

                @Override
                public void onPlaybackStateChanged(int state) {
                    String s = stateName(state) + (exoPlayer != null && exoPlayer.getPlayWhenReady() ? "/PLAYING" : "/PAUSED");
                    Log.i(TAG, "[EXOPLAYER_STATE] " + s);
                    if (state == Player.STATE_READY) {
                        progressHint.setVisibility(View.GONE);
                    }
                }

                @Override
                public void onVideoSizeChanged(VideoSize videoSize) {
                    exoVideoWidth = videoSize.width;
                    exoVideoHeight = videoSize.height;
                    exoPixelWidthHeightRatio = videoSize.pixelWidthHeightRatio > 0f
                            ? videoSize.pixelWidthHeightRatio : 1.0f;
                    Log.i(TAG, "[EXOPLAYER_VID_SIZE] " + exoVideoWidth + "x" + exoVideoHeight
                            + " sar=" + exoPixelWidthHeightRatio);
                    updateExoPlayerViewAspectRatio();
                }

                @Override
                public void onPlayerError(PlaybackException error) {
                    String err = "ERR code=" + error.errorCode + " " + error.getMessage();
                    Log.e(TAG, "[EXOPLAYER_ERR] " + err, error);
                    updateDebugPanel("EXO_ERR", "播放出错 (" + error.errorCode + ")");
                }
            });

            TextureView textureView = new TextureView(this);
            textureView.setKeepScreenOn(true);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    Gravity.CENTER);
            textureView.setLayoutParams(lp);
            exoPlayer.setVideoTextureView(textureView);

            // 插入在索引 1（紧跟在 WebView 之后），保证频道名、进度、频道列表、数字输入始终在视频之上
            rootContainer.addView(textureView, Math.min(1, rootContainer.getChildCount()));
            exoPlayerView = textureView;
            updateExoPlayerViewAspectRatio();

            MediaSource ms = hlsFactory.createMediaSource(MediaItem.fromUri(m3u8Url));
            exoPlayer.setMediaSource(ms);
            exoPlayer.prepare();
            exoPlayer.setPlayWhenReady(true);
        } catch (Throwable t) {
            Log.e(TAG, "[EXOPLAYER_ERR] 创建 ExoPlayer 失败: " + t.getMessage(), t);
            releaseExoPlayer();
            if (expectedOfficialUrl != null && !isDestroyed) {
                loadYangshipinWithHeaders(expectedOfficialUrl);
            }
            updateDebugPanel("EXO_ERR", "原生播放器初始化失败");
        }
    }

    private void releaseExoPlayer() {
        try {
            exoPlayerActive = false;
            exoVideoWidth = 0;
            exoVideoHeight = 0;
            exoPixelWidthHeightRatio = 1.0f;
            if (exoPlayer != null) {
                Log.i(TAG, "[EXOPLAYER_RELEASE] 释放 ExoPlayer");
                try { exoPlayer.setPlayWhenReady(false); } catch (Throwable ignored) {}
                try { exoPlayer.stop(); } catch (Throwable ignored) {}
                try { exoPlayer.clearMediaItems(); } catch (Throwable ignored) {}
                try { exoPlayer.release(); } catch (Throwable ignored) {}
                exoPlayer = null;
            }
            if (exoPlayerView != null && rootContainer != null) {
                try { rootContainer.removeView(exoPlayerView); } catch (Throwable ignored) {}
                exoPlayerView = null;
            }
            if (webView != null && !isDestroyed) {
                try { webView.resumeTimers(); } catch (Throwable ignored) {}
                try { webView.onResume(); } catch (Throwable ignored) {}
                try { webView.setVisibility(View.VISIBLE); } catch (Throwable ignored) {}
            }
        } catch (Throwable t) {
            Log.e(TAG, "[EXOPLAYER_RELEASE_ERR] 释放异常: " + t.getMessage(), t);
        }
    }

    private void exitCustomFullscreen() {
        if (customFullscreenView == null) return;
        View viewToRemove = customFullscreenView;
        WebChromeClient.CustomViewCallback cb = customFullscreenCallback;
        customFullscreenView = null;
        customFullscreenCallback = null;
        if (cb != null) {
            try {
                cb.onCustomViewHidden();
            } catch (Throwable ignored) {
            }
        }
        if (rootContainer != null) {
            try {
                rootContainer.removeView(viewToRemove);
            } catch (Throwable ignored) {
            }
        }
        if (webView != null && !exoPlayerActive && !isDestroyed) {
            webView.setVisibility(View.VISIBLE);
        }
    }

    @Override
    protected void onDestroy() {
        isDestroyed = true;
        cancelPendingChecks();
        scheduler.shutdownNow();
        handler.removeCallbacksAndMessages(null);
        channelHint.removeCallbacks(hideChannelHint);
        exitCustomFullscreen();
        releaseExoPlayer();
        if (webView != null) {
            try {
                webView.stopLoading();
                webView.loadUrl("about:blank");
                webView.setWebChromeClient(null);
                webView.setWebViewClient(new WebViewClient());
                if (rootContainer != null) {
                    rootContainer.removeView(webView);
                }
                webView.destroy();
            } catch (Throwable ignored) {
            }
            webView = null;
        }
        super.onDestroy();
    }

    // ==================== 频道列表 ====================

    private static int extractChannelNumber(String name) {
        if (name == null) return 999;
        int idx = name.indexOf("CCTV-");
        if (idx < 0) return 999;
        int start = idx + 5;
        int end = start;
        while (end < name.length() && Character.isDigit(name.charAt(end))) end++;
        if (end == start) return 999;
        try {
            return Integer.parseInt(name.substring(start, end));
        } catch (NumberFormatException e) {
            return 999;
        }
    }

    private void buildSortedChannelList() {
        sortedChannelIndices = new ArrayList<>();
        List<Integer> cctvIndices = new ArrayList<>();
        List<Integer> otherIndices = new ArrayList<>();
        for (int i = 0; i < ChannelCatalog.CHANNELS.size(); i++) {
            int n = extractChannelNumber(ChannelCatalog.CHANNELS.get(i).name);
            if (n == 999) otherIndices.add(i);
            else cctvIndices.add(i);
        }
        Collections.sort(cctvIndices, (a, b) -> {
            int numA = extractChannelNumber(ChannelCatalog.CHANNELS.get(a).name);
            int numB = extractChannelNumber(ChannelCatalog.CHANNELS.get(b).name);
            return Integer.compare(numA, numB);
        });
        sortedChannelIndices.addAll(cctvIndices);
        sortedChannelIndices.addAll(otherIndices);
    }

    private void showChannelList() {
        if (sortedChannelIndices == null) buildSortedChannelList();
        channelListItems.removeAllViews();
        selectedListIndex = 0;
        for (int i = 0; i < sortedChannelIndices.size(); i++) {
            final int listPos = i;
            int origIdx = sortedChannelIndices.get(i);
            Channel ch = ChannelCatalog.CHANNELS.get(origIdx);
            int displayNum = i + 1;
            TextView tv = new TextView(this);
            tv.setText(displayNum + ". " + ch.name);
            tv.setTextSize(16);
            tv.setPadding(24, 16, 16, 16);
            tv.setTextColor(Color.WHITE);
            tv.setClickable(true);
            tv.setOnClickListener(v -> {
                selectedListIndex = listPos;
                selectChannelFromList();
            });
            if (origIdx == channelIndex) {
                selectedListIndex = i;
            }
            channelListItems.addView(tv);
        }
        channelListScroll.setVisibility(View.VISIBLE);
        channelListVisible = true;
        updateListHighlight();
    }

    private void hideChannelList() {
        channelListScroll.setVisibility(View.GONE);
        channelListVisible = false;
    }

    private void updateListHighlight() {
        for (int i = 0; i < channelListItems.getChildCount(); i++) {
            TextView tv = (TextView) channelListItems.getChildAt(i);
            if (i == selectedListIndex) {
                tv.setBackgroundColor(Color.parseColor("#CCFF8800"));
                tv.setTextColor(Color.BLACK);
                channelListScroll.post(() ->
                        channelListScroll.smoothScrollTo(0, Math.max(0, tv.getTop() - 50)));
            } else {
                tv.setBackgroundColor(Color.TRANSPARENT);
                tv.setTextColor(Color.WHITE);
            }
        }
    }

    private void selectChannelFromList() {
        if (sortedChannelIndices == null || selectedListIndex < 0 || selectedListIndex >= sortedChannelIndices.size()) {
            hideChannelList();
            return;
        }
        int origIdx = sortedChannelIndices.get(selectedListIndex);
        hideChannelList();
        loadChannel(origIdx);
    }

    // ==================== 数字输入 ====================

    private void handleNumberInput(int digit) {
        if (numberInputTimeoutRunnable != null) {
            handler.removeCallbacks(numberInputTimeoutRunnable);
        }
        if (pendingNumber.length() < 2) {
            pendingNumber.append(digit);
        }
        String numStr = pendingNumber.toString();
        numberInputHint.setText(numStr);
        numberInputHint.setVisibility(View.VISIBLE);
        final String finalNum = numStr;
        numberInputTimeoutRunnable = () -> {
            numberInputHint.setVisibility(View.GONE);
            pendingNumber.setLength(0);
            try {
                int chNum = Integer.parseInt(finalNum);
                jumpToChannelNumber(chNum);
            } catch (NumberFormatException ignored) {
            }
        };
        handler.postDelayed(numberInputTimeoutRunnable, 3000);
    }

    /**
     * 按频道列表显示的 1..N 编号直接跳转，与频道列表左侧序号保持严格一致。
     */
    private void jumpToChannelNumber(int num) {
        if (sortedChannelIndices == null) buildSortedChannelList();
        if (num >= 1 && num <= sortedChannelIndices.size()) {
            int origIdx = sortedChannelIndices.get(num - 1);
            loadChannel(origIdx);
            return;
        }
        updateDebugPanel("未找到", "频道 " + num + " (范围 1-" + sortedChannelIndices.size() + ")");
    }

    private void enterImmersiveMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            getWindow().setDecorFitsSystemWindows(false);
            WindowInsetsController controller = getWindow().getInsetsController();
            if (controller != null) {
                controller.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                controller.setSystemBarsBehavior(
                        WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        }
    }

    private boolean needsDesktopUA(String url) {
        if (url == null) return false;
        String lc = url.toLowerCase(Locale.ROOT);
        return lc.contains("yangshipin.cn/tv/home") && lc.contains("pid=");
    }

    /**
     * 需要拦截清流 .m3u8 并切 ExoPlayer 原生播放的站点：
     * - 央视频桌面端 (CCTV-6)：绕过 WebView SurfaceView overlay 有声无画问题
     * 注意：广西台 (tv.gxtv.cn) 使用当虹云 DHYPlayer 解密 source=2 加密流（WebGL #dhc-canvas），
     * 必须留在 WebView 内由 DHYPlayer 解密播放，不可切 ExoPlayer。
     */
    private boolean needsExoPlayerOnM3u8(String url) {
        return needsDesktopUA(url);
    }

    /**
     * 判断 URL 路径部分是否以 .m3u8 结尾（避免误匹配统计上报 URL 的 query 参数中的 index.m3u8）。
     */
    private static boolean isM3u8Url(String url) {
        if (url == null) return false;
        int q = url.indexOf('?');
        String path = q >= 0 ? url.substring(0, q) : url;
        int h = path.indexOf('#');
        if (h >= 0) path = path.substring(0, h);
        return path.toLowerCase(Locale.ROOT).endsWith(".m3u8");
    }

    private boolean isOfficialCctvUrl(String url) {
        try {
            String host = new URI(url).getHost();
            if (host == null) return false;
            host = host.toLowerCase(Locale.ROOT);
            if (host.equals("cctv.com") || host.endsWith(".cctv.com")) return true;
            if (host.equals("cntv.cn") || host.endsWith(".cntv.cn")) return true;
            if (host.equals("cctvpics.com") || host.endsWith(".cctvpics.com")) return true;
            if (host.equals("gxtv.cn") || host.endsWith(".gxtv.cn")) return true;
            if (host.equals("liangtv.cn") || host.endsWith(".liangtv.cn")) return true;
            if (host.equals("alicdn.com") || host.endsWith(".alicdn.com")) return true;
            if (host.equals("aliyun.com") || host.endsWith(".aliyun.com")) return true;
            if (host.equals("yangshipin.cn") || host.endsWith(".yangshipin.cn")) return true;
            if (host.equals("ysp.cctv.cn") || host.endsWith(".ysp.cctv.cn")) return true;
            if (host.equals("smtcdns.net") || host.endsWith(".smtcdns.net")) return true;
            return false;
        } catch (Exception ignored) {
            return false;
        }
    }

    private static String shortenUrl(String url) {
        if (url == null) return "null";
        if (url.length() <= 90) return url;
        return url.substring(0, 70) + "..." + url.substring(url.length() - 18);
    }

    /**
     * 右上角提示：显示加载进度与必要用户提示（频道未找到 / 网络错误 / 播放异常），3 秒后自动隐藏。
     */
    private void updateDebugPanel(String title, String extra) {
        if (title == null || isDestroyed) return;
        boolean shouldShow = title.startsWith("PROGRESS")
                || title.equals("未找到")
                || title.equals("MAIN_FRAME_ERROR")
                || title.equals("EXO_ERR");
        if (!shouldShow) return;

        String display = title;
        if (extra != null && !extra.isEmpty()) {
            int nl = extra.indexOf('\n');
            String firstLine = nl > 0 ? extra.substring(0, nl) : extra;
            display = title.equals("MAIN_FRAME_ERROR") || title.equals("EXO_ERR")
                    ? firstLine : (title + " " + firstLine);
        }
        if (display.length() > 80) display = display.substring(0, 80);
        progressHint.setText(display);
        progressHint.setVisibility(View.VISIBLE);
        handler.removeCallbacks(hideProgressHint);
        handler.postDelayed(hideProgressHint, 3000);
    }

    private static class LoggingWebChromeClient extends WebChromeClient {
        private final MainActivity activity;
        private int lastProgressShown = -1;

        LoggingWebChromeClient(MainActivity a) {
            this.activity = a;
        }

        @Override
        public void onProgressChanged(WebView view, int newProgress) {
            super.onProgressChanged(view, newProgress);
            if (activity == null || activity.isDestroyed || activity.exoPlayerActive) return;
            int bucket = newProgress == 100 ? 100 : (newProgress / 25) * 25;
            if (bucket != lastProgressShown) {
                lastProgressShown = bucket;
                activity.updateDebugPanel("PROGRESS " + newProgress + "%", null);
            }
        }

        @Override
        public void onShowCustomView(View view, CustomViewCallback callback) {
            super.onShowCustomView(view, callback);
            if (activity == null || activity.isDestroyed) return;
            if (activity.customFullscreenView != null) {
                callback.onCustomViewHidden();
                return;
            }
            activity.customFullscreenCallback = callback;
            activity.customFullscreenView = view;
            // 插入在索引 1（紧跟在 WebView 之后），不遮挡频道提示、频道列表和数字输入
            activity.rootContainer.addView(view,
                    Math.min(1, activity.rootContainer.getChildCount()),
                    new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT));
            activity.webView.setVisibility(View.GONE);
            Log.i(TAG, "WebView 进入 HTML5 原生全屏模式");
        }

        @Override
        public void onHideCustomView() {
            super.onHideCustomView();
            if (activity == null) return;
            activity.exitCustomFullscreen();
        }

        @Override
        public boolean onConsoleMessage(ConsoleMessage cm) {
            String msg = cm.message();
            if (msg == null) return true;
            int level = cm.messageLevel().ordinal();
            if (msg.contains("[CCTV6_") || msg.contains("[CCTV-HLS]") || msg.contains("[CCTV-M3U8]")) {
                Log.i(TAG, msg);
                return true;
            }
            if (msg.contains("parser-blocking") && msg.contains("document.write")) {
                Log.d(TAG, "[I-DW] " + msg);
                return true;
            }
            if ((msg.contains("Blocked a frame") || msg.contains("cross-origin frame")
                    || msg.contains("getWTTop") || msg.contains("SecurityError"))
                    && msg.contains("origin")) {
                Log.d(TAG, "[I-CORS] " + msg);
                return true;
            }
            switch (level) {
                case 2:
                    if (!isKnownHarmlessError(msg)) {
                        Log.e(TAG, "[E] " + msg + "  @ " + cm.sourceId() + ":" + cm.lineNumber());
                    }
                    break;
                case 1:
                    Log.w(TAG, "[W] " + msg + "  @ " + cm.sourceId() + ":" + cm.lineNumber());
                    break;
                default:
                    Log.d(TAG, "[I] " + msg);
                    break;
            }
            return true;
        }
    }
}
