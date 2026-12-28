package com.example.cctvofficialnavigator;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.util.TypedValue;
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
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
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
 * - CCTV-6 (yangshipin.cn desktop page) intercepts clean HLS and plays natively via ExoPlayer + TextureView.
 * - Guangxi TV (tv.gxtv.cn) plays encrypted source=2 streams via built-in DHYPlayer WebGL canvas (#dhc-canvas).
 * - A native TV loading curtain hides raw page loading/default video posters and fades out smoothly on first frame.
 */
public final class MainActivity extends Activity {
    private static final String TAG = "CCTV-TV";
    private static final String PREFS_NAME = "cctv_box_prefs";
    private static final String KEY_LAST_CHANNEL_INDEX = "last_channel_index";
    private static final String SAVED_CHANNEL_INDEX = "channel_index";

    private static final long CHANNEL_HINT_DURATION_MS = 2500L;
    private static final long STATUS_HINT_DURATION_MS = 2200L;
    private static final long DRAWER_AUTO_HIDE_MS = 8000L;
    private static final long LOADING_MAX_WAIT_MS = 6500L;
    private static final long DOUBLE_BACK_EXIT_MS = 2000L;

    /**
     * 桌面 Chrome UA。仅对央视频桌面端直播页 (yangshipin.cn/tv/home?pid=*) 使用,
     * 其余频道一律保持系统默认移动 UA。
     */
    private static final String DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36";

    /**
     * 央视频桌面端专属 JS 工具函数（幂等挂载到 window.__ysh）。
     * 所有函数第一行检查 isYsh()，非 yangshipin 页面零执行零影响。
     */
    private static final String YSH_HELPERS_JS =
            "(function(){" +
            "  if(window.__ysh)return;" +
            "  var lastLogKey='';" +
            "  var lastTextScanTs=0;" +
            "  function isYsh(){" +
            "    try{return (location.host||'').indexOf('yangshipin')>=0;}catch(e){return false;}" +
            "  }" +
            "  function lockScroll(){" +
            "    if(!isYsh())return;" +
            "    try{window.scrollTo(0,0);}catch(e){}" +
            "    try{document.documentElement.scrollTop=0;document.documentElement.scrollLeft=0;}catch(e){}" +
            "    try{document.body.scrollTop=0;document.body.scrollLeft=0;}catch(e){}" +
            "  }" +
            "  function fakeClickPlay(){" +
            "    if(!isYsh()||window.__yshClick)return;" +
            "    var vs=document.querySelectorAll('video[id^=myvideo],video');" +
            "    if(!vs||vs.length===0)return;" +
            "    var readyPaused=false;" +
            "    for(var k=0;k<vs.length;k++){" +
            "      if((vs[k].currentSrc||vs[k].src)&&vs[k].readyState>=1&&vs[k].paused){readyPaused=true;break;}" +
            "    }" +
            "    if(!readyPaused)return;" +
            "    window.__yshClick=1;" +
            "    var btns=document.querySelectorAll('.vjs-big-play-button,.cmg-play-btn,.btn-play,.play-btn,[class*=big][class*=play],[class*=vjs][class*=play]');" +
            "    for(var i=0;i<btns.length;i++){" +
            "      try{if(btns[i].offsetWidth>0)btns[i].dispatchEvent(new MouseEvent('click',{bubbles:true,cancelable:true,view:window}));}" +
            "      catch(e){try{btns[i].click();}catch(e2){}}" +
            "    }" +
            "    for(var j=0;j<vs.length;j++){" +
            "      if((vs[j].currentSrc||vs[j].src)&&vs[j].paused){" +
            "        try{vs[j].muted=true;var fp=vs[j].play();if(fp&&fp.catch)fp.catch(function(){});}catch(e){}" +
            "      }" +
            "    }" +
            "  }" +
            "  function forceVisibleDetach(){" +
            "    if(!isYsh())return;" +
            "    var vs2=document.querySelectorAll('video[id^=myvideo],video');" +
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
            "    var sel=['.video-js','.video-con','[id^=vodbox]','.tv-main-con-l-vid','.tv-main-con-l'];" +
            "    var el=null;var hitIdx=-1;" +
            "    for(var si=0;si<sel.length;si++){" +
            "      try{var e=document.querySelector(sel[si]);if(e&&e.querySelector&&e.querySelector('video')){el=e;hitIdx=si;break;}}catch(err){}" +
            "    }" +
            "    if(el){" +
            "      if(el.parentNode&&el.parentNode!==document.body){" +
            "        try{el.parentNode.removeChild(el);document.body.insertBefore(el,document.body.firstChild);el.__cctvStyled=0;}catch(err){}" +
            "      }" +
            "      if(!el.__cctvStyled||el.style.position!=='fixed'){" +
            "        el.__cctvStyled=1;" +
            "        try{" +
            "          el.style.setProperty('position','fixed','important');el.style.setProperty('left','0','important');el.style.setProperty('top','0','important');" +
            "          el.style.setProperty('width','100vw','important');el.style.setProperty('height','100vh','important');" +
            "          el.style.setProperty('min-width','100vw','important');el.style.setProperty('min-height','100vh','important');" +
            "          el.style.setProperty('max-width','none','important');el.style.setProperty('max-height','none','important');" +
            "          el.style.setProperty('overflow','visible','important');el.style.setProperty('z-index','2147483647','important');" +
            "          el.style.setProperty('background','#000','important');el.style.setProperty('display','block','important');" +
            "          el.style.setProperty('visibility','visible','important');el.style.setProperty('opacity','1','important');" +
            "          el.style.setProperty('transform','none','important');el.style.setProperty('margin','0','important');el.style.setProperty('padding','0','important');" +
            "        }catch(err){}" +
            "      }" +
            "    }" +
            "    var elDetached=!!(el&&el.parentNode===document.body);" +
            "    for(var hi=0;hi<hideSels.length;hi++){" +
            "      if(!elDetached&&hideSels[hi]==='#app')continue;" +
            "      try{" +
            "        var hns=document.querySelectorAll(hideSels[hi]);" +
            "        for(var hj=0;hj<hns.length;hj++){" +
            "          var hn=hns[hj];" +
            "          if(!hn||hn===el||hn.tagName==='VIDEO'||(hn.querySelector&&hn.querySelector('video')))continue;" +
            "          if(hn.style.display!=='none'){" +
            "            hn.style.setProperty('display','none','important');" +
            "            hn.style.setProperty('visibility','hidden','important');" +
            "            hn.style.setProperty('opacity','0','important');" +
            "            hn.style.setProperty('z-index','-1','important');" +
            "          }" +
            "        }" +
            "      }catch(err){}" +
            "    }" +
            "    var hasPlayingVideo=false;" +
            "    for(var vi=0;vi<vs2.length;vi++){" +
            "      try{" +
            "        var vv=vs2[vi];" +
            "        if(!vv.paused&&vv.videoWidth>0)hasPlayingVideo=true;" +
            "        if(!vv.__cctvStyled||vv.style.position!=='relative'){" +
            "          vv.__cctvStyled=1;" +
            "          vv.style.setProperty('position','relative','important');" +
            "          vv.style.setProperty('width','100%','important');vv.style.setProperty('height','100%','important');" +
            "          vv.style.setProperty('min-width','100%','important');vv.style.setProperty('min-height','100%','important');" +
            "          vv.style.setProperty('max-width','none','important');vv.style.setProperty('max-height','none','important');" +
            "          vv.style.setProperty('left','0','important');vv.style.setProperty('top','0','important');" +
            "          vv.style.setProperty('object-fit','contain','important');" +
            "          vv.style.setProperty('background','#000','important');vv.style.setProperty('display','block','important');" +
            "          vv.style.setProperty('visibility','visible','important');vv.style.setProperty('opacity','1','important');" +
            "          vv.style.setProperty('transform','none','important');vv.style.setProperty('overflow','visible','important');" +
            "          vv.style.setProperty('margin','0','important');vv.style.setProperty('padding','0','important');" +
            "        }" +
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
    private FrameLayout rootContainer;

    // 原生换台加载遮罩
    private FrameLayout loadingOverlay;
    private TextView loadingChannelBadge;
    private TextView loadingChannelName;
    private ProgressBar loadingProgressBar;
    private ProgressBar loadingSpinner;
    private TextView loadingStatusText;
    private boolean loadingOverlayVisible = false;
    private int currentLoadingProgress = 0;

    // 左上角频道胶囊卡片
    private LinearLayout channelHintBox;
    private TextView channelHintNum;
    private TextView channelHint;
    private TextView channelHintSub;

    // 右上角状态反馈胶囊
    private TextView progressHint;

    // 左侧频道列表抽屉
    private LinearLayout channelDrawer;
    private TextView channelDrawerCount;
    private LinearLayout channelCategoryTabs;
    private ScrollView channelListScroll;
    private LinearLayout channelListItems;
    private static final String[] DRAWER_CATEGORIES = {
            "全部", Channel.CAT_CCTV, Channel.CAT_WEISHI, Channel.CAT_LOCAL
    };
    private int selectedCategoryIndex = 0;
    private final List<Integer> visibleDrawerIndices = new ArrayList<>();

    // 居中数字直跳卡片
    private LinearLayout numberInputBox;
    private TextView numberInputHint;
    private TextView numberInputPreview;

    private int channelIndex;
    private int previousChannelIndex = -1;
    private long lastBackPressTimeMs = 0L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable hideChannelHint = () -> fadeOutView(channelHintBox, 260L);
    private final Runnable hideProgressHint = () -> fadeOutView(progressHint, 220L);
    private final Runnable autoHideDrawerRunnable = this::hideChannelList;
    private Runnable loadingFallbackRunnable;
    private Runnable netErrorRetryRunnable;

    private GestureDetector gestureDetector;

    // 频道列表状态
    private boolean channelListVisible = false;
    private int selectedListIndex = 0;
    private List<Integer> sortedChannelIndices;

    // 数字输入缓冲
    private final StringBuilder pendingNumber = new StringBuilder();
    private Runnable numberInputTimeoutRunnable;

    // 后台诊断线程
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
    private final List<ScheduledFuture<?>> pendingChecks = new ArrayList<>();

    // 跨线程共享状态
    private volatile String capturedM3u8Url;
    private volatile boolean hlsPlayerInjected;
    private volatile int loadGeneration = 0;
    private volatile int committedGeneration = 0;
    private volatile int mainFrameErrorGen = 0;
    private volatile boolean currentUseExoOnM3u8 = false;
    private volatile boolean exoPlayerActive = false;
    private volatile boolean isDestroyed = false;
    private volatile int autoReloadCount = 0;
    private static final int MAX_AUTO_RELOAD = 2;
    private int redirectRetryCount = 0;
    private static final int MAX_REDIRECT_RETRY = 3;

    private volatile boolean pausedByLifecycle = false;

    // HTML5 全屏自定义视图
    private View customFullscreenView;
    private WebChromeClient.CustomViewCallback customFullscreenCallback;

    private volatile String expectedOfficialUrl;

    // ExoPlayer 原生播放器（CCTV-6）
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
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            WindowManager.LayoutParams lp = window.getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            window.setAttributes(lp);
        }

        setContentView(R.layout.activity_main);
        rootContainer = findViewById(R.id.root_container);
        webView = findViewById(R.id.live_web_view);

        loadingOverlay = findViewById(R.id.loading_overlay);
        loadingChannelBadge = findViewById(R.id.loading_channel_badge);
        loadingChannelName = findViewById(R.id.loading_channel_name);
        loadingProgressBar = findViewById(R.id.loading_progress_bar);
        loadingSpinner = findViewById(R.id.loading_spinner);
        loadingStatusText = findViewById(R.id.loading_status_text);

        channelHintBox = findViewById(R.id.channel_hint_box);
        channelHintNum = findViewById(R.id.channel_hint_num);
        channelHint = findViewById(R.id.channel_hint);
        channelHintSub = findViewById(R.id.channel_hint_sub);
        progressHint = findViewById(R.id.progress_hint);

        channelDrawer = findViewById(R.id.channel_drawer);
        channelDrawerCount = findViewById(R.id.channel_drawer_count);
        channelCategoryTabs = findViewById(R.id.channel_category_tabs);
        channelListScroll = findViewById(R.id.channel_list_scroll);
        channelListItems = findViewById(R.id.channel_list_items);

        numberInputBox = findViewById(R.id.number_input_box);
        numberInputHint = findViewById(R.id.number_input_hint);
        numberInputPreview = findViewById(R.id.number_input_preview);

        webView.setBackgroundColor(Color.BLACK);

        rootContainer.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if ((r - l) != (or - ol) || (b - t) != (ob - ot)) {
                updateExoPlayerViewAspectRatio();
            }
        });

        buildSortedChannelList();
        channelDrawerCount.setText("共 " + sortedChannelIndices.size() + " 套");

        if (savedInstanceState != null) {
            channelIndex = savedInstanceState.getInt(SAVED_CHANNEL_INDEX, 0);
        } else {
            SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
            channelIndex = prefs.getInt(KEY_LAST_CHANNEL_INDEX, 0);
        }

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
            public boolean onDoubleTap(MotionEvent e) {
                if (!channelListVisible) {
                    reloadCurrentChannel();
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

    /**
     * JS -> Android 桥接：视频首帧或广西台 WebGL 画布就绪后立即通知原生层淡出加载遮罩，
     * 并在检测到硬件解码异常绿屏帧时静默重载恢复。
     */
    private final class CctvBridge {
        @JavascriptInterface
        public void onVideoReady(final int gen, final int vw, final int vh) {
            handler.post(() -> {
                if (isDestroyed || gen != loadGeneration || exoPlayerActive) return;
                String quality = formatQualityLabel(vw, vh, false);
                dismissLoadingOverlay(gen, quality);
            });
        }

        @JavascriptInterface
        public void onGreenFrameDetected(final int gen) {
            handler.post(() -> {
                if (isDestroyed || gen != loadGeneration || exoPlayerActive) return;
                Log.w(TAG, "[GREEN_FRAME_RECOVERY] 检测到解码绿屏帧 (gen=" + gen
                        + ", retry=" + autoReloadCount + "/" + MAX_AUTO_RELOAD + ")");
                if (autoReloadCount < MAX_AUTO_RELOAD && expectedOfficialUrl != null) {
                    triggerChannelAutoRetry(gen, "正在优化视频解码...");
                } else {
                    dismissLoadingOverlay(gen, "高清直播");
                }
            });
        }
    }

    private static String formatQualityLabel(int vw, int vh, boolean nativeExo) {
        String prefix = nativeExo ? "原生硬解 " : "";
        if (vh >= 1000 || vw >= 1800) return prefix + "1080P 超清直播";
        if (vh >= 700 || vw >= 1200) return prefix + "720P 高清直播";
        if (vh > 0) return prefix + vh + "P 高清直播";
        return prefix + "高清直播";
    }

    private int dpToPx(int dp) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, dp, getResources().getDisplayMetrics()));
    }

    private int getDisplayNumberForIndex(int origIdx) {
        if (sortedChannelIndices == null) buildSortedChannelList();
        int pos = sortedChannelIndices.indexOf(origIdx);
        return pos >= 0 ? (pos + 1) : (origIdx + 1);
    }

    private void fadeOutView(View view, long durationMs) {
        if (view == null || view.getVisibility() != View.VISIBLE) return;
        view.animate().cancel();
        view.animate()
                .alpha(0f)
                .setDuration(durationMs)
                .withEndAction(() -> {
                    view.setVisibility(View.GONE);
                    view.setAlpha(1f);
                })
                .start();
    }

    private void showLoadingOverlay(Channel channel, int displayNum) {
        if (loadingFallbackRunnable != null) {
            handler.removeCallbacks(loadingFallbackRunnable);
        }
        loadingOverlay.animate().cancel();
        loadingOverlay.setAlpha(1f);
        loadingOverlay.setVisibility(View.VISIBLE);
        loadingOverlayVisible = true;
        currentLoadingProgress = 16;

        loadingChannelBadge.setText(String.format(Locale.ROOT, "CH %02d", displayNum));
        loadingChannelName.setText(channel.name);
        loadingProgressBar.setProgress(currentLoadingProgress);
        loadingSpinner.setVisibility(View.VISIBLE);
        loadingStatusText.setText("正在连接官方直播信号...");

        scheduleLoadingOverlayFallback(loadGeneration);
    }

    private void scheduleLoadingOverlayFallback(final int gen) {
        if (loadingFallbackRunnable != null) {
            handler.removeCallbacks(loadingFallbackRunnable);
        }
        loadingFallbackRunnable = () -> {
            if (isDestroyed || pausedByLifecycle || gen != loadGeneration || !loadingOverlayVisible
                    || mainFrameErrorGen == gen) return;
            if (committedGeneration != gen) {
                // 目标频道页面尚未提交，绝不揭开遮罩暴露旧台冻结画面
                loadingStatusText.setText("信号连接较慢，正在重连官方直播...");
            } else {
                // 已提交但尚未收到首帧通知：检查是否实际已有健康画面，绝不盲目揭幕暴露黑屏/绿屏/空白页
                webView.evaluateJavascript(
                        "(function(){" +
                        "  var v=document.querySelector('video[id^=myvideo]')||document.querySelector('.video-js video')||document.getElementById('h5player_player')||document.querySelector('video');" +
                        "  if(v&&!v.paused&&v.videoWidth>0&&v.readyState>=2&&v.currentTime>0.05){" +
                        "    if((v.__cctvGreenCount&&v.__cctvGreenCount>0)||window.__cctvGreenNotified===" + gen + ")return 'WAIT';" +
                        "    if(window.__cctvCheckFrameHealth&&window.__cctvCheckFrameHealth(v)!=='OK')return 'WAIT';" +
                        "    return 'VIDEO:'+v.videoWidth+'x'+v.videoHeight;" +
                        "  }" +
                        "  var dhc=document.querySelector('#dhc-canvas canvas');" +
                        "  if(dhc&&dhc.width>0&&dhc.height>0){return 'CANVAS:1920x1080';}" +
                        "  return 'WAIT';" +
                        "})()",
                        val -> {
                            if (isDestroyed || pausedByLifecycle || gen != loadGeneration
                                    || !loadingOverlayVisible || mainFrameErrorGen == gen) return;
                            String res = decodeJsString(val);
                            if (res != null && (res.startsWith("VIDEO:") || res.startsWith("CANVAS:"))) {
                                dismissLoadingOverlay(gen, res.contains("1920") ? "1080P 超清直播" : "高清直播");
                            } else {
                                loadingStatusText.setText("正在缓冲高清画面，请稍候...");
                            }
                        });
            }
            loadingFallbackRunnable = () -> {
                if (!isDestroyed && !pausedByLifecycle && gen == loadGeneration
                        && loadingOverlayVisible && mainFrameErrorGen != gen) {
                    loadingSpinner.setVisibility(View.GONE);
                    loadingStatusText.setText("信号响应超时，按 ▶ 刷新重试或 ▲▼ 换台");
                }
            };
            handler.postDelayed(loadingFallbackRunnable, 16000L);
        };
        handler.postDelayed(loadingFallbackRunnable, LOADING_MAX_WAIT_MS);
    }

    private void updateLoadingProgress(int targetProgress, String statusText) {
        if (!loadingOverlayVisible || isDestroyed) return;
        if (targetProgress > currentLoadingProgress) {
            currentLoadingProgress = Math.min(95, targetProgress);
            loadingProgressBar.setProgress(currentLoadingProgress);
        }
        if (statusText != null && !statusText.isEmpty()) {
            loadingStatusText.setText(statusText);
        }
    }

    private void dismissLoadingOverlay(int gen, String qualitySubtitle) {
        if (isDestroyed || gen != loadGeneration) return;
        if (loadingFallbackRunnable != null) {
            handler.removeCallbacks(loadingFallbackRunnable);
            loadingFallbackRunnable = null;
        }
        if (loadingOverlayVisible) {
            loadingOverlayVisible = false;
            loadingProgressBar.setProgress(100);
            fadeOutView(loadingOverlay, 260L);
            Channel ch = ChannelCatalog.CHANNELS.get(channelIndex);
            showChannelHint(ch.name, getDisplayNumberForIndex(channelIndex), qualitySubtitle);
        } else if (qualitySubtitle != null && channelHintBox.getVisibility() == View.VISIBLE) {
            channelHintSub.setText(qualitySubtitle);
        }
    }

    private void showStatusToast(String message) {
        if (isDestroyed || message == null || message.isEmpty()) return;
        String display = message.length() > 60 ? message.substring(0, 60) : message;
        progressHint.animate().cancel();
        progressHint.setText(display);
        progressHint.setAlpha(0f);
        progressHint.setVisibility(View.VISIBLE);
        progressHint.animate().alpha(1f).setDuration(160L).start();
        handler.removeCallbacks(hideProgressHint);
        handler.postDelayed(hideProgressHint, STATUS_HINT_DURATION_MS);
    }

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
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
            webView.setBackgroundColor(Color.BLACK);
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

        webView.addJavascriptInterface(new CctvBridge(), "CctvBridge");

        boolean isDebuggable = (getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0;
        WebView.setWebContentsDebuggingEnabled(isDebuggable);

        webView.setWebChromeClient(new LoggingWebChromeClient(this));
        webView.setWebViewClient(new WebViewClient() {
            private boolean handleOverrideUrlLoading(String url) {
                if (url == null || "about:blank".equals(url)) return false;
                if (isMobileYangshipinDomain(url) && expectedOfficialUrl != null
                        && isYangshipinDesktopUrl(expectedOfficialUrl)) {
                    if (redirectRetryCount < MAX_REDIRECT_RETRY) {
                        redirectRetryCount++;
                        Log.w(TAG, "拦截到跳 m.yangshipin.cn, 重试第 " + redirectRetryCount + " 次 -> " + expectedOfficialUrl);
                        loadDesktopPageWithHeaders(expectedOfficialUrl);
                        return true;
                    } else {
                        Log.e(TAG, "防重定向重试已达 " + MAX_REDIRECT_RETRY + " 次上限, 放行");
                    }
                }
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
                return handleOverrideUrlLoading(url);
            }

            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                super.onPageStarted(view, url, favicon);
                if (url == null || "about:blank".equals(url) || exoPlayerActive) return;
                Log.d(TAG, "onPageStarted -> " + shortenUrl(url));
                if (isMobileYangshipinDomain(url) && expectedOfficialUrl != null
                        && isYangshipinDesktopUrl(expectedOfficialUrl) && redirectRetryCount < MAX_REDIRECT_RETRY) {
                    redirectRetryCount++;
                    Log.w(TAG, "onPageStarted 发现被重定向到 m.yangshipin.cn, 重试第 " + redirectRetryCount + " 次");
                    final int gen = loadGeneration;
                    final String target = expectedOfficialUrl;
                    handler.post(() -> {
                        if (!isDestroyed && gen == loadGeneration && !exoPlayerActive) {
                            loadDesktopPageWithHeaders(target);
                        }
                    });
                    return;
                }
                redirectRetryCount = 0;
                if (!isMatchingChannelPage(url, expectedOfficialUrl)) {
                    Log.d(TAG, "忽略非目标频道 onPageStarted -> " + shortenUrl(url));
                    return;
                }
                mainFrameErrorGen = 0;
                if (netErrorRetryRunnable != null) {
                    handler.removeCallbacks(netErrorRetryRunnable);
                    netErrorRetryRunnable = null;
                }
                committedGeneration = loadGeneration;
                updateLoadingProgress(28, "正在解析官方直播页面...");
                if (!needsDesktopUA(url)) {
                    injectDocumentWritePatch(view);
                }
                injectM3u8Capture(view);
                injectFastLoading(view);
                injectAutoFullscreen(view, loadGeneration);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                if (url == null || "about:blank".equals(url) || exoPlayerActive) return;
                Log.d(TAG, "onPageFinished -> " + shortenUrl(url));
                if (isMobileYangshipinDomain(url) && expectedOfficialUrl != null
                        && isYangshipinDesktopUrl(expectedOfficialUrl) && redirectRetryCount < MAX_REDIRECT_RETRY) {
                    redirectRetryCount++;
                    Log.w(TAG, "onPageFinished 仍在 m.yangshipin.cn, 第 " + redirectRetryCount + " 次重加载");
                    final int gen = loadGeneration;
                    final String target = expectedOfficialUrl;
                    handler.postDelayed(() -> {
                        if (!isDestroyed && gen == loadGeneration && !exoPlayerActive) {
                            loadDesktopPageWithHeaders(target);
                        }
                    }, 300);
                    return;
                }
                if (!isMatchingChannelPage(url, expectedOfficialUrl)) {
                    Log.d(TAG, "忽略非目标频道 onPageFinished -> " + shortenUrl(url));
                    return;
                }
                if (mainFrameErrorGen == loadGeneration) {
                    Log.d(TAG, "忽略主文档报错后的 onPageFinished -> " + shortenUrl(url));
                    return;
                }
                if (committedGeneration != loadGeneration) {
                    Log.d(TAG, "忽略未提交/已中止旧加载的 onPageFinished -> " + shortenUrl(url));
                    return;
                }
                updateLoadingProgress(80, "正在缓冲高清画面...");
                injectAutoFullscreen(view, loadGeneration);
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                if (isDestroyed || request == null || request.getUrl() == null) return null;
                final int reqGen = loadGeneration;
                final boolean useExo = currentUseExoOnM3u8;
                String url = request.getUrl().toString();
                if (isM3u8Url(url)) {
                    if (committedGeneration != reqGen) {
                        Log.d(TAG, "忽略切台前旧页面残留 m3u8 (gen=" + reqGen + ", committed=" + committedGeneration + "): " + shortenUrl(url));
                        return null;
                    }
                    String targetUrl = expectedOfficialUrl;
                    String targetPid = extractQueryParam(targetUrl, "pid");
                    String streamPid = extractQueryParam(url, "pid");
                    if (targetPid != null && streamPid != null && !targetPid.equals(streamPid)) {
                        Log.d(TAG, "忽略跨频道残留 m3u8 (targetPid=" + targetPid + ", streamPid=" + streamPid + "): " + shortenUrl(url));
                        return null;
                    }
                    boolean isFirstM3u8 = false;
                    if (reqGen == loadGeneration && capturedM3u8Url == null) {
                        capturedM3u8Url = url;
                        isFirstM3u8 = true;
                        Log.i(TAG, "拦截到 m3u8: " + url);
                        handler.post(() -> {
                            if (!isDestroyed && reqGen == loadGeneration) {
                                updateLoadingProgress(86, "已连接流媒体，即将呈现画面...");
                            }
                        });
                    }
                    boolean isEncryptedWebM3u8 = url.contains("_web.m3u8");
                    boolean isGuangxiStream = url.contains("liangtv.cn") || url.contains("gxtv.cn");
                    boolean willCallExo = useExo && !exoPlayerActive && !isEncryptedWebM3u8 && !isGuangxiStream;
                    String streamTag = isEncryptedWebM3u8
                            ? "CMG加密流(WebView)"
                            : (willCallExo ? "HLS清流(ExoPlayer)" : "WebView流");
                    String m3u8Log = "M3U8 " + (willCallExo ? "SWITCH_EXO" : "KEEP_WEBVIEW") + " [" + streamTag + "] " + shortenUrl(url);
                    if (isFirstM3u8 || willCallExo) {
                        Log.i(TAG, m3u8Log);
                    } else {
                        Log.d(TAG, m3u8Log);
                    }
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
                            playHlsWithExoPlayer(finalM3u8Url, reqGen);
                        });
                    }
                }
                return null;
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                super.onReceivedError(view, request, error);
                if (request == null || !request.isForMainFrame() || exoPlayerActive || isDestroyed) return;
                String reqUrl = request.getUrl() != null ? request.getUrl().toString() : null;
                String desc = error.getDescription() != null ? error.getDescription().toString() : "";
                if (desc.contains("ERR_ABORTED")) {
                    Log.d(TAG, "忽略已中止的主文档请求错误: " + desc + " URL=" + shortenUrl(reqUrl));
                    return;
                }
                if (reqUrl != null && expectedOfficialUrl != null && !isMatchingChannelPage(reqUrl, expectedOfficialUrl)) {
                    Log.d(TAG, "忽略非目标频道主文档错误: " + error.getErrorCode() + " URL=" + shortenUrl(reqUrl));
                    return;
                }
                final int errCode = error.getErrorCode();
                final int gen = loadGeneration;
                String msg = "NET_ERR: " + errCode + " " + desc + " URL=" + reqUrl;
                Log.e(TAG, msg);

                mainFrameErrorGen = gen;
                committedGeneration = 0;
                cancelPendingChecks();
                if (loadingFallbackRunnable != null) {
                    handler.removeCallbacks(loadingFallbackRunnable);
                    loadingFallbackRunnable = null;
                }
                if (netErrorRetryRunnable != null) {
                    handler.removeCallbacks(netErrorRetryRunnable);
                    netErrorRetryRunnable = null;
                }

                if (autoReloadCount < MAX_AUTO_RELOAD && !pausedByLifecycle && expectedOfficialUrl != null) {
                    if (loadingOverlayVisible) {
                        loadingSpinner.setVisibility(View.VISIBLE);
                        loadingStatusText.setText("网络连接异常 (" + errCode + ")，即将自动重连...");
                    }
                    netErrorRetryRunnable = () -> {
                        netErrorRetryRunnable = null;
                        if (!isDestroyed && !pausedByLifecycle && gen == loadGeneration
                                && !exoPlayerActive && mainFrameErrorGen == gen) {
                            triggerChannelAutoRetry(gen, "网络连接异常，正在自动重连...");
                        }
                    };
                    handler.postDelayed(netErrorRetryRunnable, 2500L);
                } else if (loadingOverlayVisible) {
                    loadingSpinner.setVisibility(View.GONE);
                    loadingStatusText.setText("网络连接失败 (" + errCode + ")，按 ▶ 重试或 ▲▼ 换台");
                } else {
                    showStatusToast("网络加载失败，按 ▶ 刷新重试");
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
        if (m.contains("requestfullscreen") && m.contains("user gesture")) return true;
        return false;
    }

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
                "      if(s.src){el.src=s.src;el.async=!!(s.async||s.defer);}" +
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
                "    'video::-webkit-media-controls,video::-webkit-media-controls-enclosure,video::-webkit-media-controls-start-playback-button{display:none!important;opacity:0!important;-webkit-appearance:none!important}'+" +
                "    '.vjs-big-play-button,.vjs-poster,.vjs-control-bar,.vjs-text-track-display,.vjs-error-display,.vjs-loading-spinner,.vjs-modal-dialog,.xgplayer-controls,.dplayer-controller,.kk-player-control{display:none!important;opacity:0!important;visibility:hidden!important}'+" +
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
                "    if(Date.now()-window.__cctvFlStart<30000){window.__cctvFlTimer=setTimeout(FastLoading,200);}else{window.__cctvFlTimer=null;}" +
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
     * 自动全屏、自动播放，并在检测到视频首帧或广西台 WebGL 画布就绪后通知 CctvBridge 揭开加载遮罩。
     */
    private void injectAutoFullscreen(WebView view, int gen) {
        String js =
                "(function(){" +
                YSH_HELPERS_JS +
                "  var __gen=" + gen + ";" +
                "  if(window.__cctvAutoFsTimer){clearTimeout(window.__cctvAutoFsTimer);window.__cctvAutoFsTimer=null;}" +
                "  function notifyReady(vw,vh){" +
                "    if(window.__cctvReadyNotified===__gen)return;" +
                "    window.__cctvReadyNotified=__gen;" +
                "    try{if(window.CctvBridge&&window.CctvBridge.onVideoReady){window.CctvBridge.onVideoReady(__gen,vw||0,vh||0);}}catch(e){}" +
                "  }" +
                "  function checkFrameHealth(v){" +
                "    if(!v||v.paused||v.videoWidth<=0||v.readyState<2)return 'WAIT';" +
                "    if(v.currentTime<=0.05)return 'WAIT';" +
                "    try{" +
                "      var c=window.__cctvProbeCanvas||(window.__cctvProbeCanvas=document.createElement('canvas'));" +
                "      if(c.width!==16)c.width=16;if(c.height!==16)c.height=16;" +
                "      var ctx=c.getContext('2d',{willReadFrequently:true});" +
                "      ctx.clearRect(0,0,16,16);" +
                "      ctx.drawImage(v,0,0,16,16);" +
                "      var img=ctx.getImageData(0,0,16,16).data;" +
                "      var pts=[[4,6],[12,6],[4,10],[12,10],[6,13],[10,13]];" +
                "      var allZero=true,allGreen=true;" +
                "      var minR=255,maxR=0,minG=255,maxG=0,minB=255,maxB=0;" +
                "      for(var i=0;i<pts.length;i++){" +
                "        var o=(pts[i][1]*16+pts[i][0])*4;" +
                "        var r=img[o],g=img[o+1],b=img[o+2],a=img[o+3];" +
                "        if(a>10)allZero=false;" +
                "        if(!(r<=18&&g>=110&&g<=165&&b<=18&&a>=240))allGreen=false;" +
                "        if(r<minR)minR=r;if(r>maxR)maxR=r;" +
                "        if(g<minG)minG=g;if(g>maxG)maxG=g;" +
                "        if(b<minB)minB=b;if(b>maxB)maxB=b;" +
                "      }" +
                "      if(allZero)return 'WAIT';" +
                "      if(allGreen&&(maxR-minR<=6)&&(maxG-minG<=6)&&(maxB-minB<=6))return 'GREEN';" +
                "      return 'OK';" +
                "    }catch(e){" +
                "      return 'OK';" +
                "    }" +
                "  }" +
                "  window.__cctvCheckFrameHealth=checkFrameHealth;" +
                "  function evaluateVideoReady(v){" +
                "    if(!v||window.__cctvReadyNotified===__gen)return;" +
                "    var fh=checkFrameHealth(v);" +
                "    if(fh==='OK'){" +
                "      v.__cctvGreenCount=0;" +
                "      v.__cctvFirstGreenAt=0;" +
                "      notifyReady(v.videoWidth,v.videoHeight);" +
                "    }else if(fh==='GREEN'){" +
                "      var nowG=Date.now();" +
                "      if(!v.__cctvFirstGreenAt)v.__cctvFirstGreenAt=nowG;" +
                "      v.__cctvGreenCount=(v.__cctvGreenCount||0)+1;" +
                "      if(v.__cctvGreenCount>=3&&(nowG-v.__cctvFirstGreenAt>=600)&&window.__cctvGreenNotified!==__gen){" +
                "        window.__cctvGreenNotified=__gen;" +
                "        try{if(window.CctvBridge&&window.CctvBridge.onGreenFrameDetected){window.CctvBridge.onGreenFrameDetected(__gen);}}catch(e){}" +
                "      }" +
                "    }" +
                "  }" +
                "  var lastZScanTs=0;" +
                "  function ForceFullscreen(){" +
                "    var isYshPage=!!(window.__ysh&&window.__ysh.is());" +
                "    if(isYshPage){window.__ysh.lockScroll();window.__ysh.fakeClickPlay();window.__ysh.forceVisibleDetach();}" +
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
                "      if(!v.__cctvSeenAt)v.__cctvSeenAt=Date.now();" +
                "      try{v.volume=1;if(v.hasAttribute('poster'))v.removeAttribute('poster');}catch(e){}" +
                "      if(!v.__cctvReadyHooked){" +
                "        v.__cctvReadyHooked=true;" +
                "        var onFrame=function(){evaluateVideoReady(v);};" +
                "        v.addEventListener('playing',onFrame);" +
                "        v.addEventListener('timeupdate',onFrame);" +
                "        v.addEventListener('loadeddata',onFrame);" +
                "      }" +
                "      if(!v.paused&&v.videoWidth>0&&v.readyState>=2){" +
                "        evaluateVideoReady(v);" +
                "        if(v.muted&&!v.__cctvUnmutedOnce){" +
                "          v.__cctvUnmutedOnce=true;" +
                "          try{v.muted=false;v.volume=1;}catch(e){}" +
                "          if(v.__cctvVjsPlayer){try{v.__cctvVjsPlayer.muted(false);}catch(e){}}" +
                "        }" +
                "      }" +
                "      var hasMediaSrc=!!(v.currentSrc||v.src||v.readyState>=1||v.querySelector('source'));" +
                "      var canAutoplay=isYshPage?(hasMediaSrc&&(v.readyState>=1||Date.now()-v.__cctvSeenAt>2000)):hasMediaSrc;" +
                "      try{" +
                "        if(v.paused&&canAutoplay&&!v.__cctvAutoplayStarted){" +
                "          v.__cctvAutoplayStarted=true;" +
                "          v.muted=true;" +
                "          var pp=v.__cctvVjsPlayer?v.__cctvVjsPlayer.play():v.play();" +
                "          var p2=(pp&&pp.then)?pp:Promise.resolve();" +
                "          p2.then(function(){" +
                "            setTimeout(function(){" +
                "              try{v.muted=false;}catch(e){}" +
                "              if(v.__cctvVjsPlayer){try{v.__cctvVjsPlayer.muted(false);}catch(e){}}" +
                "            },1200);" +
                "            try{if(v.webkitRequestFullscreen&&!v.__cctvFsRequested){v.__cctvFsRequested=true;var fr=v.webkitRequestFullscreen();if(fr&&fr.catch)fr.catch(function(){});}}catch(e){}" +
                "          }).catch(function(){" +
                "            v.__cctvAutoplayStarted=false;" +
                "            var b=document.querySelector('.vjs-big-play-button');" +
                "            if(b){try{b.click();}catch(e2){}}" +
                "          });" +
                "        }" +
                "      }catch(e){}" +
                "      try{if(!v.paused&&v.webkitRequestFullscreen&&!v.__cctvFsRequested){v.__cctvFsRequested=true;var fr2=v.webkitRequestFullscreen();if(fr2&&fr2.catch)fr2.catch(function(){});}}catch(e){}" +
                "      if(!isYshPage){" +
                "        if((location.host||'').indexOf('kankanews')>=0){" +
                "          try{" +
                "            var vp=document.querySelector('meta[name=viewport]');" +
                "            if(!vp){vp=document.createElement('meta');vp.name='viewport';(document.head||document.documentElement).appendChild(vp);}" +
                "            if(vp.content!=='width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no'){vp.content='width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no';}" +
                "            document.documentElement.style.setProperty('min-width','0','important');" +
                "            document.body.style.setProperty('min-width','0','important');" +
                "            document.documentElement.style.setProperty('width','100%','important');" +
                "            document.body.style.setProperty('width','100%','important');" +
                "            if(v.parentNode&&v.parentNode!==document.body){" +
                "              document.body.insertBefore(v,document.body.firstChild);" +
                "            }" +
                "            var kids=document.body.children;" +
                "            for(var ki=0;ki<kids.length;ki++){" +
                "              if(kids[ki]!==v&&kids[ki].style.display!=='none'){kids[ki].style.setProperty('display','none','important');}" +
                "            }" +
                "          }catch(e){}" +
                "        }" +
                "        v.style.position='fixed';" +
                "        v.style.display='block';" +
                "        v.style.visibility='visible';" +
                "        v.style.opacity='1';" +
                "        v.style.left='0';" +
                "        v.style.top='0';" +
                "        v.style.width='100%';" +
                "        v.style.height='100%';" +
                "        v.style.minWidth='100%';" +
                "        v.style.minHeight='100%';" +
                "        v.style.zIndex='2147483647';" +
                "        v.style.objectFit='contain';" +
                "        v.style.background='#000';" +
                "      }" +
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
                "      var ld=document.querySelector('#player .loading-layer');" +
                "      if(dhcCanvas.width>0&&dhcCanvas.height>0&&(!ld||ld.className.indexOf('hidden')>=0)){" +
                "        setTimeout(function(){notifyReady(1920,1080);},280);" +
                "      }" +
                "    }" +
                "    var yshDetached=isYshPage&&!!document.querySelector('body > .video-js, body > .video-con, body > [id^=vodbox]');" +
                "    if(!yshDetached){" +
                "      var yshContainers=document.querySelectorAll('.tv,.tv-main,.tv-main-con,.tv-main-con-l,.tv-main-con-l-vid,[id^=vodbox],.video-con,.video-js,.vjs-tech,.vjs-fluid');" +
                "      for(var yi=0;yi<yshContainers.length;yi++){" +
                "        var yc=yshContainers[yi];" +
                "        if(yc.__cctvStyled)continue;" +
                "        yc.style.position='absolute';yc.style.left='0';yc.style.top='0';" +
                "        yc.style.width='100vw';yc.style.height='100vh';" +
                "        yc.style.zIndex='999998';yc.style.background='#000';" +
                "        yc.style.margin='0';yc.style.padding='0';yc.style.overflow='visible';" +
                "      }" +
                "    }" +
                "    var vjsDecor=document.querySelectorAll('.vjs-big-play-button,.vjs-poster,.vjs-control-bar,.vjs-loading-spinner,.vjs-error-display,.vjs-modal-dialog,.vjs-text-track-display,.vjs-title-bar');" +
                "    for(var vj=0;vj<vjsDecor.length;vj++){var d=vjsDecor[vj];if(d.style.display!=='none'){d.style.display='none';d.style.visibility='hidden';d.style.opacity='0';}}" +
                "    var aliContainers=document.querySelectorAll('#J_prismPlayer,#prismPlayer,#live_prismPlayer,#play-box,#videoBox,#playBox');" +
                "    for(var ai=0;ai<aliContainers.length;ai++){" +
                "      var ap=aliContainers[ai];" +
                "      if(ap.style.position!=='fixed'){" +
                "        ap.style.position='fixed';ap.style.left='0';ap.style.top='0';" +
                "        ap.style.width='100vw';ap.style.height='100vh';" +
                "        ap.style.zIndex='999998';ap.style.background='#000';" +
                "        ap.style.margin='0';ap.style.padding='0';" +
                "      }" +
                "    }" +
                "    var prismDecor=document.querySelectorAll('.prism-controlbar,.prism-big-play-btn,.prism-cover,.prism-watermark,.prism-live-tip,.prism-info-panel,.prism-fullscreen-btn');" +
                "    for(var pi=0;pi<prismDecor.length;pi++){if(prismDecor[pi].style.display!=='none')prismDecor[pi].style.display='none';}" +
                "    var yspDecor=document.querySelectorAll(" +
                "      '.ysp-header,.ysp-footer,.ysp-login,.ysp-download,.ysp-related,.ysp-program,.ysp-side-nav,.ysp-detail,.ysp-epg,.ysp-recommend,'+" +
                "      '.app-download-btn,.follow-btn,.attention-btn,.login-bar,.share-box,.program-list,.recommend-list,.comment-box,.bottom-copyright,'+" +
                "      '.txp_layer_bottom,.txp_top_title,.txp_vip_tip,.txp_mini_tip,.txp_btn,.txp_right_menu,'+" +
                "      '.header-b,.header-b-l,.header-b-m,.header-b-r,.tv-home-list,.searchMinHeight,'+" +
                "      '.tv-main-con-r,.tv-right-con,.right-side-wrap,.tv-aside,.tv-right,'+" +
                "      '.channel-scroll,.channel-tabs-wrapper,.channel-nav-wrap,.channel-nav,'+" +
                "      '.live-tip,.copyright-bar,.footer-bar,.top-banner,.bottom-banner,.app-promo,'+" +
                "      '#YSP_HEADER,#YSP_FOOTER,#ysp_download,#ysp_login,#ysp_attention,#ysp_share,#ysp_program,#ysp_related,#ysp_recommend');" +
                "    for(var di=0;di<yspDecor.length;di++){if(yspDecor[di].style.display!=='none')yspDecor[di].style.display='none';}" +
                "    var ifs=document.querySelectorAll('iframe');" +
                "    for(var fi=0;fi<ifs.length;fi++){if(ifs[fi].style.display!=='none')ifs[fi].style.display='none';}" +
                "    var mediaEl=v||dhcCanvas;" +
                "    if(mediaEl&&!isYshPage){" +
                "      var node=mediaEl.parentNode;" +
                "      while(node&&node!==document.body&&node!==document.documentElement){" +
                "        node.style.overflow='visible';" +
                "        node.style.width='100vw';" +
                "        node.style.height='100vh';" +
                "        node=node.parentNode;" +
                "      }" +
                "      var nowZ=Date.now();" +
                "      if(window.__cctvReadyNotified!==__gen&&nowZ-lastZScanTs>=1500){" +
                "        lastZScanTs=nowZ;" +
                "        var all=document.querySelectorAll('*');" +
                "        for(var zi=0;zi<all.length;zi++){" +
                "          var el=all[zi];" +
                "          if(el===mediaEl||el.contains(mediaEl)||mediaEl.contains(el)||el.id==='player'||el.id==='dhc-canvas')continue;" +
                "          var z=parseInt(window.getComputedStyle(el).zIndex)||0;" +
                "          if(z>=999990){el.style.display='none';}" +
                "        }" +
                "      }" +
                "    }" +
                "  }" +
                "  ForceFullscreen();" +
                "  var count=0;" +
                "  function loop(){" +
                "    ForceFullscreen();" +
                "    count++;" +
                "    var nextDelay=(window.__cctvReadyNotified===__gen)?1000:300;" +
                "    if(count<100){window.__cctvAutoFsTimer=setTimeout(loop,nextDelay);}else{window.__cctvAutoFsTimer=null;}" +
                "  }" +
                "  window.__cctvAutoFsTimer=setTimeout(loop,300);" +
                "})()";
        view.evaluateJavascript(js, null);
    }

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

    private void reloadCurrentChannel() {
        showStatusToast("正在刷新当前频道...");
        loadChannel(channelIndex);
    }

    private void switchToPreviousChannel() {
        if (previousChannelIndex >= 0 && previousChannelIndex != channelIndex) {
            loadChannel(previousChannelIndex);
        } else {
            showStatusToast("暂无上一观看频道");
        }
    }

    private void loadChannel(int requestedIndex) {
        handler.removeCallbacksAndMessages(null);
        progressHint.setVisibility(View.GONE);
        channelHintBox.setVisibility(View.GONE);
        if (channelListVisible) hideChannelList();
        clearNumberInput();

        int count = ChannelCatalog.CHANNELS.size();
        int nextIndex = ((requestedIndex % count) + count) % count;
        if (loadGeneration > 0 && nextIndex != channelIndex) {
            previousChannelIndex = channelIndex;
        }
        channelIndex = nextIndex;
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .edit()
                .putInt(KEY_LAST_CHANNEL_INDEX, channelIndex)
                .apply();

        loadGeneration++;
        committedGeneration = 0;
        mainFrameErrorGen = 0;
        netErrorRetryRunnable = null;
        capturedM3u8Url = null;
        hlsPlayerInjected = false;
        autoReloadCount = 0;
        redirectRetryCount = 0;
        exitCustomFullscreen();

        Channel channel = ChannelCatalog.CHANNELS.get(channelIndex);
        expectedOfficialUrl = channel.officialUrl;

        final boolean useDesktop = needsDesktopUA(channel.officialUrl);
        currentUseExoOnM3u8 = needsExoPlayerOnM3u8(channel.officialUrl);
        releaseExoPlayer();

        // 立刻升起原生 TV 换台遮罩，彻底遮挡加载过渡与网页原始状态
        showLoadingOverlay(channel, getDisplayNumberForIndex(channelIndex));

        try {
            webView.evaluateJavascript(
                    "(function(){if(window.__cctvAutoFsTimer){clearTimeout(window.__cctvAutoFsTimer);window.__cctvAutoFsTimer=null;}" +
                    "if(window.__cctvFlTimer){clearTimeout(window.__cctvFlTimer);window.__cctvFlTimer=null;}" +
                    "var vs=document.querySelectorAll('video');for(var i=0;i<vs.length;i++){try{vs[i].pause();vs[i].muted=true;vs[i].removeAttribute('src');vs[i].load();}catch(e){}}})()",
                    null);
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
            loadDesktopPageWithHeaders(channel.officialUrl);
        } else {
            webView.loadUrl(channel.officialUrl);
        }
        scheduleWhiteScreenCheck();
    }

    private void loadDesktopPageWithHeaders(String url) {
        String referer = "https://www.yangshipin.cn/";
        try {
            URI u = new URI(url);
            if (u.getScheme() != null && u.getHost() != null) {
                referer = u.getScheme() + "://" + u.getHost() + "/";
            }
        } catch (Exception ignored) {
        }
        Map<String, String> headers = new HashMap<>();
        headers.put("X-Requested-With", "");
        headers.put("Referer", referer);
        headers.put("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8,application/signed-exchange;v=b3;q=0.7");
        headers.put("Accept-Language", "zh-CN,zh;q=0.9,en-US;q=0.8,en;q=0.7");
        if (isYangshipinDesktopUrl(url)) {
            headers.put("Cache-Control", "max-age=0");
            headers.put("Sec-Fetch-Dest", "document");
            headers.put("Sec-Fetch-Mode", "navigate");
            headers.put("Sec-Fetch-Site", "same-origin");
            headers.put("Sec-Fetch-User", "?1");
            headers.put("Upgrade-Insecure-Requests", "1");
        }
        Log.i(TAG, "loadDesktopPageWithHeaders -> " + url);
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

    private void showChannelHint(String channelName, int displayNum, String subtitle) {
        if (channelListVisible) return;
        handler.removeCallbacks(hideChannelHint);
        channelHintBox.animate().cancel();
        channelHintNum.setText(String.format(Locale.ROOT, "%02d", displayNum));
        channelHint.setText(channelName);
        channelHintSub.setText(subtitle != null && !subtitle.isEmpty() ? subtitle : "高清直播");
        channelHintBox.setAlpha(0f);
        channelHintBox.setVisibility(View.VISIBLE);
        channelHintBox.animate().alpha(1f).setDuration(200L).start();
        handler.postDelayed(hideChannelHint, CHANNEL_HINT_DURATION_MS);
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
        return candidate.startsWith("http") && isM3u8Url(candidate) ? candidate : null;
    }

    private void triggerChannelAutoRetry(int gen, String statusMessage) {
        if (isDestroyed || pausedByLifecycle || gen != loadGeneration || exoPlayerActive || expectedOfficialUrl == null) return;
        if (autoReloadCount >= MAX_AUTO_RELOAD) return;
        autoReloadCount++;
        final String target = expectedOfficialUrl;
        Log.w(TAG, "[AUTO_RETRY #" + autoReloadCount + "/" + MAX_AUTO_RELOAD + "] gen=" + gen
                + " reason=" + statusMessage + " -> " + target);

        committedGeneration = 0;
        mainFrameErrorGen = 0;
        capturedM3u8Url = null;
        hlsPlayerInjected = false;
        redirectRetryCount = 0;
        if (netErrorRetryRunnable != null) {
            handler.removeCallbacks(netErrorRetryRunnable);
            netErrorRetryRunnable = null;
        }

        // 即使先前已揭幕（如播放中途绿屏/黑屏诊断触发重载），也重新升起遮罩避免暴露原始白屏/黑屏重载
        Channel ch = ChannelCatalog.CHANNELS.get(channelIndex);
        loadingOverlay.animate().cancel();
        loadingOverlay.setAlpha(1f);
        loadingOverlay.setVisibility(View.VISIBLE);
        loadingOverlayVisible = true;
        loadingChannelBadge.setText(String.format(Locale.ROOT, "CH %02d", getDisplayNumberForIndex(channelIndex)));
        loadingChannelName.setText(ch.name);
        currentLoadingProgress = 24;
        loadingProgressBar.setProgress(currentLoadingProgress);
        loadingSpinner.setVisibility(View.VISIBLE);
        loadingStatusText.setText(statusMessage);

        try {
            webView.evaluateJavascript(
                    "(function(){if(window.__cctvAutoFsTimer){clearTimeout(window.__cctvAutoFsTimer);window.__cctvAutoFsTimer=null;}" +
                    "if(window.__cctvFlTimer){clearTimeout(window.__cctvFlTimer);window.__cctvFlTimer=null;}" +
                    "var vs=document.querySelectorAll('video');for(var i=0;i<vs.length;i++){try{vs[i].pause();vs[i].muted=true;vs[i].removeAttribute('src');vs[i].load();}catch(e){}}})()",
                    null);
            webView.stopLoading();
            if (autoReloadCount >= 2) {
                webView.clearCache(false);
            }
            if (needsDesktopUA(target)) {
                loadDesktopPageWithHeaders(target);
            } else {
                webView.loadUrl(target);
            }
        } catch (Throwable ignored) {
        }
        scheduleWhiteScreenCheck();
        scheduleLoadingOverlayFallback(gen);
    }

    private void doWhiteScreenCheck(int gen, long elapsedMs) {
        if (isDestroyed || pausedByLifecycle || gen != loadGeneration || exoPlayerActive) return;
        if (mainFrameErrorGen == gen) return;
        if (committedGeneration != gen) {
            Log.w(TAG, "目标页面尚未提交(" + elapsedMs + "ms, gen=" + gen + ", committed=" + committedGeneration + ")");
            if ((elapsedMs == 5000L || elapsedMs == 10000L)
                    && autoReloadCount < MAX_AUTO_RELOAD && expectedOfficialUrl != null) {
                triggerChannelAutoRetry(gen, "连接超时，正在重新请求信号...");
            }
            return;
        }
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
                "    if(st==='PLAYING'&&v.readyState>=2&&v.currentTime>0.1){" +
                "      try{" +
                "        var c=document.createElement('canvas');c.width=16;c.height=16;" +
                "        var ctx=c.getContext('2d',{willReadFrequently:true});ctx.drawImage(v,0,0,16,16);" +
                "        var img=ctx.getImageData(0,0,16,16).data;" +
                "        var pts=[[4,6],[12,6],[4,10],[12,10],[6,13],[10,13]];" +
                "        var allG=true,minR=255,maxR=0,minG=255,maxG=0,minB=255,maxB=0;" +
                "        for(var pi=0;pi<pts.length;pi++){" +
                "          var o=(pts[pi][1]*16+pts[pi][0])*4;" +
                "          var r=img[o],g=img[o+1],b=img[o+2],a=img[o+3];" +
                "          if(!(r<=18&&g>=110&&g<=165&&b<=18&&a>=240))allG=false;" +
                "          if(r<minR)minR=r;if(r>maxR)maxR=r;" +
                "          if(g<minG)minG=g;if(g>maxG)maxG=g;" +
                "          if(b<minB)minB=b;if(b>maxB)maxB=b;" +
                "        }" +
                "        if(allG&&(maxR-minR<=6)&&(maxG-minG<=6)&&(maxB-minB<=6))st='GREEN_SCREEN';" +
                "      }catch(e){}" +
                "    }" +
                "    return 'OK:'+st+' src='+(v.src||v.currentSrc||'none').substring(0,60)+'|M3U8='+m3u8+'|'+diag;" +
                "  }" +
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
            if (isDestroyed || pausedByLifecycle || gen != loadGeneration || exoPlayerActive || mainFrameErrorGen == gen) return;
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
            boolean canFallbackHls = capturedM3u8Url != null
                    && !capturedM3u8Url.contains("_web.m3u8")
                    && !hlsPlayerInjected;
            boolean isYangshipin = expectedOfficialUrl != null && isYangshipinDesktopUrl(expectedOfficialUrl);
            if (state.startsWith("NO_VIDEO")) {
                Log.w(TAG, "=== 白屏诊断(" + elapsedMs + "ms) ===\n" + state);
                boolean isCompleteNoVideo = state.contains("RS=complete") && state.contains("videos=0");
                boolean isEmptyBody = state.endsWith("BODY=") || state.contains("BODY=\n");
                boolean isErrorPage = state.contains("URL=chrome-error://");
                if (isErrorPage && autoReloadCount < MAX_AUTO_RELOAD) {
                    triggerChannelAutoRetry(gen, "页面加载异常，正在自动重连...");
                } else if (elapsedMs == 5000L && capturedM3u8Url == null && isCompleteNoVideo
                        && (isEmptyBody || isYangshipin) && autoReloadCount < MAX_AUTO_RELOAD) {
                    triggerChannelAutoRetry(gen, "页面渲染空白，正在自动重载...");
                } else if (elapsedMs >= 10000L && canFallbackHls) {
                    hlsPlayerInjected = true;
                    injectHlsPlayer(capturedM3u8Url);
                } else if (elapsedMs >= 10000L && !canFallbackHls && autoReloadCount < MAX_AUTO_RELOAD) {
                    triggerChannelAutoRetry(gen, "未检测到视频画面，正在自动重试...");
                }
            } else if (state.contains("GREEN_SCREEN")) {
                Log.w(TAG, "=== 绿屏诊断(" + elapsedMs + "ms) ===\n" + state);
                if (autoReloadCount < MAX_AUTO_RELOAD) {
                    triggerChannelAutoRetry(gen, "正在优化视频解码...");
                }
            } else if (state.contains("BLACK_SCREEN")) {
                Log.w(TAG, "=== 有声音无画面(" + elapsedMs + "ms) ===\n" + state);
                if (elapsedMs >= 10000L && canFallbackHls) {
                    hlsPlayerInjected = true;
                    injectHlsPlayer(capturedM3u8Url);
                } else if (elapsedMs >= 10000L && autoReloadCount < MAX_AUTO_RELOAD) {
                    triggerChannelAutoRetry(gen, "画面缓冲超时，正在切换线路重连...");
                }
            } else if (state.contains("PAUSED")) {
                Log.i(TAG, "=== 视频暂停重试(" + elapsedMs + "ms) === " + state);
                if (elapsedMs >= 10000L && canFallbackHls) {
                    hlsPlayerInjected = true;
                    injectHlsPlayer(capturedM3u8Url);
                } else if (elapsedMs >= 10000L && autoReloadCount < MAX_AUTO_RELOAD
                        && (loadingOverlayVisible || state.contains("src=none") || state.contains("vw=0"))) {
                    triggerChannelAutoRetry(gen, "播放启动超时，正在自动重连...");
                } else {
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
                            "  if(!(v.currentSrc||v.src))return 'no_src_yet';" +
                            "  var pp=null;if(window.videojs&&v.id){try{pp=window.videojs.getPlayer(v.id);}catch(e){pp=null;}}" +
                            "  v.muted=true;" +
                            "  var p2=pp?pp.play():v.play();if(!(p2&&p2.then))p2=Promise.resolve();" +
                            "  p2.then(function(){" +
                            "    setTimeout(function(){try{v.muted=false;}catch(e){}if(pp){try{pp.muted(false);}catch(e2){}}},1200);" +
                            "    try{if(v.webkitRequestFullscreen&&!v.__cctvFsRequested){v.__cctvFsRequested=true;var fr=v.webkitRequestFullscreen();if(fr&&fr.catch)fr.catch(function(){});}}catch(e){}" +
                            "  }).catch(function(){" +
                            "    var b=document.querySelector('.vjs-big-play-button');if(b){try{b.click();}catch(e2){}}" +
                            "  });" +
                            "  return 'attempted_paused_retry';" +
                            "})()",
                            null);
                }
            } else {
                Log.i(TAG, "PLAYING(" + elapsedMs + "ms): " + state);
                if (loadingOverlayVisible) {
                    dismissLoadingOverlay(gen, state.contains("dhc-webgl-canvas") ? "1080P 超清直播" : "高清直播");
                }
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
            if (isTouchInsideView(channelDrawer, ev)) {
                resetDrawerAutoHide();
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
            int code = event.getKeyCode();
            // 数字键 0-9：智能数字直跳
            if (code >= KeyEvent.KEYCODE_0 && code <= KeyEvent.KEYCODE_9) {
                handleNumberInput(code - KeyEvent.KEYCODE_0);
                return true;
            }
            // OK / Enter：数字输入中立即跳转；列表可见时选中；否则打开频道列表
            if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
                if (pendingNumber.length() > 0) {
                    confirmPendingNumberImmediately();
                    return true;
                }
                if (channelListVisible) {
                    selectChannelFromList();
                } else {
                    showChannelList();
                }
                return true;
            }
            // 返回键：依次关闭列表 -> 取消数字输入 -> 退出全屏 -> 二次确认防误退
            if (code == KeyEvent.KEYCODE_BACK) {
                if (channelListVisible) {
                    hideChannelList();
                    return true;
                }
                if (pendingNumber.length() > 0) {
                    clearNumberInput();
                    return true;
                }
                if (customFullscreenView != null) {
                    exitCustomFullscreen();
                    return true;
                }
                long now = SystemClock.uptimeMillis();
                if (now - lastBackPressTimeMs <= DOUBLE_BACK_EXIT_MS) {
                    finish();
                } else {
                    lastBackPressTimeMs = now;
                    showStatusToast("再按一次返回键退出应用");
                }
                return true;
            }
            // 左键：列表可见时切换上一个分类；正常观看时一键回看上一个频道
            if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (channelListVisible) {
                    switchDrawerCategory(-1);
                    resetDrawerAutoHide();
                } else {
                    switchToPreviousChannel();
                }
                return true;
            }
            // 右键：列表可见时切换下一个分类；列表关闭时一键刷新当前频道
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (channelListVisible) {
                    switchDrawerCategory(1);
                    resetDrawerAutoHide();
                    return true;
                } else {
                    reloadCurrentChannel();
                    return true;
                }
            }
            // 上键 / 频道- / PageUp：列表循环上移，否则上一台
            if (code == KeyEvent.KEYCODE_DPAD_UP
                    || code == KeyEvent.KEYCODE_CHANNEL_DOWN
                    || code == KeyEvent.KEYCODE_PAGE_UP) {
                if (channelListVisible) {
                    int n = visibleDrawerIndices.size();
                    if (n > 0) {
                        selectedListIndex = (selectedListIndex - 1 + n) % n;
                        updateListHighlight();
                        resetDrawerAutoHide();
                    }
                } else {
                    switchRelativeChannel(-1);
                }
                return true;
            }
            // 下键 / 频道+ / PageDown：列表循环下移，否则下一台
            if (code == KeyEvent.KEYCODE_DPAD_DOWN
                    || code == KeyEvent.KEYCODE_CHANNEL_UP
                    || code == KeyEvent.KEYCODE_PAGE_DOWN) {
                if (channelListVisible) {
                    int n = visibleDrawerIndices.size();
                    if (n > 0) {
                        selectedListIndex = (selectedListIndex + 1) % n;
                        updateListHighlight();
                        resetDrawerAutoHide();
                    }
                } else {
                    switchRelativeChannel(1);
                }
                return true;
            }
            // 菜单键：切换频道列表
            if (code == KeyEvent.KEYCODE_MENU) {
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
        cancelPendingChecks();
        if (loadingFallbackRunnable != null) {
            handler.removeCallbacks(loadingFallbackRunnable);
        }
        if (netErrorRetryRunnable != null) {
            handler.removeCallbacks(netErrorRetryRunnable);
            netErrorRetryRunnable = null;
        }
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
                if (loadingOverlayVisible && expectedOfficialUrl != null) {
                    if (mainFrameErrorGen == loadGeneration) {
                        if (autoReloadCount < MAX_AUTO_RELOAD) {
                            triggerChannelAutoRetry(loadGeneration, "正在重新连接官方直播...");
                        }
                    } else {
                        scheduleWhiteScreenCheck();
                        scheduleLoadingOverlayFallback(loadGeneration);
                    }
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

    private void playHlsWithExoPlayer(String m3u8Url, final int gen) {
        if (isDestroyed || m3u8Url == null || m3u8Url.isEmpty()) return;
        if (exoPlayerActive || exoPlayer != null) return;
        if (!currentUseExoOnM3u8 || rootContainer == null) return;

        try {
            exoPlayerActive = true;
            cancelPendingChecks();
            updateLoadingProgress(90, "正在启动高清原生解码...");

            webView.stopLoading();
            webView.loadUrl("about:blank");
            webView.onPause();
            webView.setVisibility(View.GONE);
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
                public void onRenderedFirstFrame() {
                    Log.i(TAG, "[EXOPLAYER_FIRST_FRAME]");
                    dismissLoadingOverlay(gen, formatQualityLabel(exoVideoWidth, exoVideoHeight, true));
                }

                @Override
                public void onPlayerError(PlaybackException error) {
                    String err = "ERR code=" + error.errorCode + " " + error.getMessage();
                    Log.e(TAG, "[EXOPLAYER_ERR] " + err, error);
                    if (loadingOverlayVisible && autoReloadCount < 1 && !isDestroyed
                            && !pausedByLifecycle && gen == loadGeneration && expectedOfficialUrl != null) {
                        releaseExoPlayer();
                        triggerChannelAutoRetry(gen, "流连接异常，正在重新获取信号...");
                        return;
                    }
                    if (loadingOverlayVisible) {
                        loadingSpinner.setVisibility(View.GONE);
                        loadingStatusText.setText("播放出错 (" + error.errorCode + ")，按 ▶ 重试或 ▲▼ 换台");
                    } else {
                        showStatusToast("播放中断，按 ▶ 刷新重试");
                    }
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

            // 插入在索引 1（紧跟在 WebView 之后），位于加载遮罩与所有 HUD 之下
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
                loadDesktopPageWithHeaders(expectedOfficialUrl);
            }
            showStatusToast("原生播放器初始化失败，已切回网页播放");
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

    // ==================== 频道列表抽屉 ====================

    private static int extractChannelNumber(String name) {
        if (name == null) return 999;
        int idx = name.indexOf("CCTV-");
        if (idx < 0) return 999;
        int start = idx + 5;
        int end = start;
        while (end < name.length() && Character.isDigit(name.charAt(end))) end++;
        if (end == start) return 999;
        // 避免将 CCTV-4K / CCTV-8K 误解析为 4 / 8 号频道而插入 CCTV-4 / CCTV-8 位置
        if (end < name.length() && (name.charAt(end) == 'K' || name.charAt(end) == 'k')) {
            return 999;
        }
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

    private void resetDrawerAutoHide() {
        handler.removeCallbacks(autoHideDrawerRunnable);
        if (channelListVisible) {
            handler.postDelayed(autoHideDrawerRunnable, DRAWER_AUTO_HIDE_MS);
        }
    }

    private void switchDrawerCategory(int delta) {
        int n = DRAWER_CATEGORIES.length;
        selectedCategoryIndex = ((selectedCategoryIndex + delta) % n + n) % n;
        renderCategoryTabs();
        rebuildDrawerListItems();
        updateListHighlight();
    }

    private void renderCategoryTabs() {
        if (channelCategoryTabs == null) return;
        channelCategoryTabs.removeAllViews();
        int padH = dpToPx(10);
        int padV = dpToPx(5);
        int gap = dpToPx(6);
        for (int i = 0; i < DRAWER_CATEGORIES.length; i++) {
            final int catIdx = i;
            boolean active = (i == selectedCategoryIndex);
            TextView tab = new TextView(this);
            tab.setText(DRAWER_CATEGORIES[i]);
            tab.setTextSize(12);
            tab.setGravity(Gravity.CENTER);
            tab.setPadding(padH, padV, padH, padV);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i < DRAWER_CATEGORIES.length - 1) lp.rightMargin = gap;
            tab.setLayoutParams(lp);
            if (active) {
                tab.setBackgroundResource(R.drawable.bg_channel_item_selected);
                tab.setTextColor(Color.parseColor("#FF0B0F19"));
                tab.setTypeface(null, Typeface.BOLD);
            } else {
                tab.setBackgroundResource(R.drawable.bg_channel_badge);
                tab.setTextColor(Color.parseColor("#CCFFFFFF"));
                tab.setTypeface(null, Typeface.NORMAL);
            }
            tab.setClickable(true);
            tab.setOnClickListener(v -> {
                selectedCategoryIndex = catIdx;
                renderCategoryTabs();
                rebuildDrawerListItems();
                updateListHighlight();
                resetDrawerAutoHide();
            });
            channelCategoryTabs.addView(tab);
        }
    }

    private void rebuildDrawerListItems() {
        if (sortedChannelIndices == null) buildSortedChannelList();
        channelListItems.removeAllViews();
        visibleDrawerIndices.clear();
        selectedListIndex = 0;

        String activeCat = DRAWER_CATEGORIES[selectedCategoryIndex];
        boolean showAll = "全部".equals(activeCat);
        int padH = dpToPx(14);
        int padV = dpToPx(11);
        int rowGap = dpToPx(4);

        for (int i = 0; i < sortedChannelIndices.size(); i++) {
            int origIdx = sortedChannelIndices.get(i);
            Channel ch = ChannelCatalog.CHANNELS.get(origIdx);
            if (!showAll && !activeCat.equals(ch.category)) continue;

            final int listPos = visibleDrawerIndices.size();
            visibleDrawerIndices.add(origIdx);
            boolean isPlaying = (origIdx == channelIndex);

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(padH, padV, padH, padV);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rowLp.bottomMargin = rowGap;
            row.setLayoutParams(rowLp);
            row.setClickable(true);
            row.setOnClickListener(v -> {
                selectedListIndex = listPos;
                selectChannelFromList();
            });

            TextView numTv = new TextView(this);
            numTv.setText(String.format(Locale.ROOT, "%02d", i + 1));
            numTv.setTextSize(13);
            numTv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            numTv.setMinWidth(dpToPx(30));

            TextView nameTv = new TextView(this);
            nameTv.setText(ch.name);
            nameTv.setTextSize(15);
            nameTv.setSingleLine(true);
            LinearLayout.LayoutParams nameLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            nameLp.leftMargin = dpToPx(6);
            nameTv.setLayoutParams(nameLp);

            TextView liveTv = new TextView(this);
            liveTv.setText(isPlaying ? "● 播放中" : "");
            liveTv.setTextSize(11);
            liveTv.setVisibility(isPlaying ? View.VISIBLE : View.GONE);

            row.addView(numTv);
            row.addView(nameTv);
            row.addView(liveTv);

            if (isPlaying) {
                selectedListIndex = listPos;
            }
            channelListItems.addView(row);
        }

        channelDrawerCount.setText(showAll
                ? ("共 " + visibleDrawerIndices.size() + " 套")
                : (activeCat + " " + visibleDrawerIndices.size() + " 套"));
    }

    private void showChannelList() {
        handler.removeCallbacks(hideChannelHint);
        channelHintBox.animate().cancel();
        channelHintBox.setVisibility(View.GONE);
        channelHintBox.setAlpha(1f);

        selectedCategoryIndex = 0;
        renderCategoryTabs();
        rebuildDrawerListItems();

        channelDrawer.animate().cancel();
        channelDrawer.setAlpha(0f);
        channelDrawer.setTranslationX(-dpToPx(20));
        channelDrawer.setVisibility(View.VISIBLE);
        channelDrawer.animate().alpha(1f).translationX(0f).setDuration(170L).start();
        channelListVisible = true;
        updateListHighlight();
        resetDrawerAutoHide();
    }

    private void hideChannelList() {
        handler.removeCallbacks(autoHideDrawerRunnable);
        if (!channelListVisible) return;
        channelListVisible = false;
        channelDrawer.animate().cancel();
        channelDrawer.animate()
                .alpha(0f)
                .translationX(-dpToPx(16))
                .setDuration(140L)
                .withEndAction(() -> {
                    channelDrawer.setVisibility(View.GONE);
                    channelDrawer.setAlpha(1f);
                    channelDrawer.setTranslationX(0f);
                })
                .start();
    }

    private void updateListHighlight() {
        for (int i = 0; i < channelListItems.getChildCount(); i++) {
            LinearLayout row = (LinearLayout) channelListItems.getChildAt(i);
            TextView numTv = (TextView) row.getChildAt(0);
            TextView nameTv = (TextView) row.getChildAt(1);
            TextView liveTv = (TextView) row.getChildAt(2);
            if (i == selectedListIndex) {
                row.setBackgroundResource(R.drawable.bg_channel_item_selected);
                numTv.setTextColor(Color.parseColor("#CC0B0F19"));
                nameTv.setTextColor(Color.parseColor("#FF0B0F19"));
                nameTv.setTypeface(null, Typeface.BOLD);
                liveTv.setTextColor(Color.parseColor("#CC0B0F19"));
                channelListScroll.post(() -> {
                    int targetY = Math.max(0, row.getTop() - channelListScroll.getHeight() / 3);
                    channelListScroll.smoothScrollTo(0, targetY);
                });
            } else {
                row.setBackgroundColor(Color.TRANSPARENT);
                numTv.setTextColor(Color.parseColor("#80FBBF24"));
                nameTv.setTextColor(Color.parseColor("#EBFFFFFF"));
                nameTv.setTypeface(null, Typeface.NORMAL);
                liveTv.setTextColor(Color.parseColor("#FF34D399"));
            }
        }
    }

    private void selectChannelFromList() {
        if (selectedListIndex < 0 || selectedListIndex >= visibleDrawerIndices.size()) {
            hideChannelList();
            return;
        }
        int origIdx = visibleDrawerIndices.get(selectedListIndex);
        hideChannelList();
        loadChannel(origIdx);
    }

    // ==================== 智能数字直跳 ====================

    private void clearNumberInput() {
        if (numberInputTimeoutRunnable != null) {
            handler.removeCallbacks(numberInputTimeoutRunnable);
            numberInputTimeoutRunnable = null;
        }
        pendingNumber.setLength(0);
        if (numberInputBox != null) {
            numberInputBox.setVisibility(View.GONE);
        }
    }

    private void confirmPendingNumberImmediately() {
        if (pendingNumber.length() == 0) return;
        String numStr = pendingNumber.toString();
        clearNumberInput();
        try {
            jumpToChannelNumber(Integer.parseInt(numStr));
        } catch (NumberFormatException ignored) {
        }
    }

    private void handleNumberInput(int digit) {
        if (sortedChannelIndices == null) buildSortedChannelList();
        if (numberInputTimeoutRunnable != null) {
            handler.removeCallbacks(numberInputTimeoutRunnable);
        }
        if (pendingNumber.length() >= 2) {
            pendingNumber.setLength(0);
        }
        pendingNumber.append(digit);

        String numStr = pendingNumber.toString();
        int parsed = Integer.parseInt(numStr);
        numberInputHint.setText(numStr);
        if (parsed >= 1 && parsed <= sortedChannelIndices.size()) {
            Channel previewCh = ChannelCatalog.CHANNELS.get(sortedChannelIndices.get(parsed - 1));
            numberInputPreview.setText(previewCh.name);
            numberInputPreview.setTextColor(Color.parseColor("#D9FFFFFF"));
        } else {
            numberInputPreview.setText("范围 1-" + sortedChannelIndices.size());
            numberInputPreview.setTextColor(Color.parseColor("#FFF87171"));
        }
        numberInputBox.setVisibility(View.VISIBLE);

        // 智能延迟：满 2 位 450ms 即切；1 位且不可能组成有效 2 位数（parsed*10 > 频道总数）750ms 即切；否则 1600ms 等第 2 位
        long delayMs;
        if (pendingNumber.length() >= 2) {
            delayMs = 450L;
        } else if (parsed * 10 > sortedChannelIndices.size()) {
            delayMs = 750L;
        } else {
            delayMs = 1600L;
        }

        numberInputTimeoutRunnable = this::confirmPendingNumberImmediately;
        handler.postDelayed(numberInputTimeoutRunnable, delayMs);
    }

    private void jumpToChannelNumber(int num) {
        if (sortedChannelIndices == null) buildSortedChannelList();
        if (num >= 1 && num <= sortedChannelIndices.size()) {
            int origIdx = sortedChannelIndices.get(num - 1);
            loadChannel(origIdx);
            return;
        }
        showStatusToast("未找到频道 " + num + "（有效范围 1-" + sortedChannelIndices.size() + "）");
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

    private boolean isYangshipinDesktopUrl(String url) {
        if (url == null) return false;
        String lc = url.toLowerCase(Locale.ROOT);
        return lc.contains("yangshipin.cn/tv/home") && lc.contains("pid=");
    }

    private boolean needsDesktopUA(String url) {
        if (url == null) return false;
        String lc = url.toLowerCase(Locale.ROOT);
        if (isYangshipinDesktopUrl(lc)) return true;
        return lc.contains("gdtv.cn/")
                || lc.contains("cztv.com/")
                || lc.contains("live.fjtv.net/")
                || lc.contains("hebtv.com/")
                || lc.contains("hebrts.cn/")
                || lc.contains("sxrtv.com/")
                || lc.contains("live.kankanews.com/");
    }

    private boolean needsExoPlayerOnM3u8(String url) {
        if (url == null) return false;
        String lc = url.toLowerCase(Locale.ROOT);
        if (isYangshipinDesktopUrl(lc)) return true;
        // 广东/浙江/福建/河北/山西官方页均返回纯净 HTTPS HLS 流，拦截后交 ExoPlayer 原生硬解
        // 上海看看新闻 CDN 带浏览器防盗链校验，留在 WebView 内无边框全屏播放
        return lc.contains("gdtv.cn/")
                || lc.contains("cztv.com/")
                || lc.contains("live.fjtv.net/")
                || lc.contains("hebtv.com/")
                || lc.contains("hebrts.cn/")
                || lc.contains("sxrtv.com/");
    }

    private static String extractQueryParam(String url, String key) {
        if (url == null || key == null) return null;
        int q = url.indexOf('?');
        if (q < 0) return null;
        int hash = url.indexOf('#', q);
        String query = hash >= 0 ? url.substring(q + 1, hash) : url.substring(q + 1);
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && key.equals(pair.substring(0, eq))) {
                return pair.substring(eq + 1);
            }
        }
        return null;
    }

    private static String extractCctvLiveSlug(String path) {
        if (path == null) return null;
        String lc = path.toLowerCase(Locale.ROOT);
        int idx = lc.indexOf("/live/");
        if (idx < 0) return null;
        int start = idx + 6;
        int end = lc.indexOf('/', start);
        String slug = end >= 0 ? lc.substring(start, end) : lc.substring(start);
        return slug.isEmpty() ? null : slug;
    }

    private static boolean isMatchingChannelPage(String currentUrl, String targetUrl) {
        if (currentUrl == null || targetUrl == null) return false;
        try {
            URI u1 = new URI(currentUrl);
            URI u2 = new URI(targetUrl);
            String h1 = u1.getHost();
            String h2 = u2.getHost();
            if (h1 == null || h2 == null) return false;
            h1 = h1.toLowerCase(Locale.ROOT);
            h2 = h2.toLowerCase(Locale.ROOT);
            if (h2.endsWith("yangshipin.cn")) {
                if (!h1.endsWith("yangshipin.cn") || isMobileYangshipinDomain(currentUrl)) return false;
                String p2 = extractQueryParam(targetUrl, "pid");
                String p1 = extractQueryParam(currentUrl, "pid");
                return p2 == null || p1 == null || p2.equals(p1);
            }
            if (h2.endsWith("cctv.com")) {
                if (!h1.endsWith("cctv.com")) return false;
                String s1 = extractCctvLiveSlug(u1.getPath());
                String s2 = extractCctvLiveSlug(u2.getPath());
                return s1 == null || s2 == null || s1.equals(s2);
            }
            if (h2.endsWith("gxtv.cn")) {
                if (!h1.endsWith("gxtv.cn")) return false;
                String path1 = u1.getPath();
                String path2 = u2.getPath();
                if (path1 != null && path2 != null
                        && path1.contains("channelivePlay_") && path2.contains("channelivePlay_")) {
                    return path1.equalsIgnoreCase(path2);
                }
                return true;
            }
            if (h2.endsWith("gdtv.cn")) {
                if (!h1.endsWith("gdtv.cn")) return false;
                String p1 = u1.getPath() != null ? u1.getPath().replaceAll("/+$", "") : "";
                String p2 = u2.getPath() != null ? u2.getPath().replaceAll("/+$", "") : "";
                return p2.isEmpty() || p1.equalsIgnoreCase(p2);
            }
            if (h2.endsWith("cztv.com")) {
                if (!h1.endsWith("cztv.com")) return false;
                String p1 = u1.getPath() != null ? u1.getPath().replaceAll("/+$", "") : "";
                String p2 = u2.getPath() != null ? u2.getPath().replaceAll("/+$", "") : "";
                return p2.isEmpty() || p1.equalsIgnoreCase(p2);
            }
            if (h2.endsWith("fjtv.net")) {
                if (!h1.endsWith("fjtv.net")) return false;
                String p1 = u1.getPath() != null ? u1.getPath().replaceAll("/+$", "") : "";
                String p2 = u2.getPath() != null ? u2.getPath().replaceAll("/+$", "") : "";
                return p2.isEmpty() || p1.equalsIgnoreCase(p2);
            }
            if (h2.endsWith("kankanews.com")) {
                if (!h1.endsWith("kankanews.com")) return false;
                String id1 = extractQueryParam(currentUrl, "id");
                String id2 = extractQueryParam(targetUrl, "id");
                return id2 == null || id1 == null || id2.equals(id1);
            }
            if (h2.endsWith("hebtv.com") || h2.endsWith("hebrts.cn")) {
                if (!h1.endsWith("hebtv.com") && !h1.endsWith("hebrts.cn")) return false;
                String idx1 = extractQueryParam(currentUrl, "index");
                String idx2 = extractQueryParam(targetUrl, "index");
                return idx2 == null || idx1 == null || idx2.equals(idx1);
            }
            if (h2.endsWith("sxrtv.com")) {
                return h1.endsWith("sxrtv.com");
            }
            return h1.equals(h2);
        } catch (Exception ignored) {
            return false;
        }
    }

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
            if (host.equals("kankanews.com") || host.endsWith(".kankanews.com")) return true;
            if (host.equals("kksmg.com") || host.endsWith(".kksmg.com")) return true;
            if (host.equals("statickksmg.com") || host.endsWith(".statickksmg.com")) return true;
            if (host.equals("gdtv.cn") || host.endsWith(".gdtv.cn")) return true;
            if (host.equals("itouchtv.cn") || host.endsWith(".itouchtv.cn")) return true;
            if (host.equals("cztv.com") || host.endsWith(".cztv.com")) return true;
            if (host.equals("fjtv.net") || host.endsWith(".fjtv.net")) return true;
            if (host.equals("hebtv.com") || host.endsWith(".hebtv.com")) return true;
            if (host.equals("hebrts.cn") || host.endsWith(".hebrts.cn")) return true;
            if (host.equals("sxrtv.com") || host.endsWith(".sxrtv.com")) return true;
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

    private static class LoggingWebChromeClient extends WebChromeClient {
        private final MainActivity activity;
        private Bitmap transparentPoster;

        LoggingWebChromeClient(MainActivity a) {
            this.activity = a;
        }

        /**
         * 彻底替换 Android WebView 默认的丑陋大灰播放键封面，返回 1x1 透明图。
         */
        @Override
        public Bitmap getDefaultVideoPoster() {
            if (transparentPoster == null) {
                transparentPoster = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
            }
            return transparentPoster;
        }

        @Override
        public void onProgressChanged(WebView view, int newProgress) {
            super.onProgressChanged(view, newProgress);
            if (activity == null || activity.isDestroyed || activity.exoPlayerActive) return;
            if (activity.mainFrameErrorGen == activity.loadGeneration
                    || activity.committedGeneration != activity.loadGeneration) return;
            int mapped = 16 + (newProgress * 64) / 100;
            String label = newProgress < 50 ? "正在连接官方直播信号..."
                    : (newProgress < 90 ? "正在解析播放器组件..." : "正在缓冲高清画面...");
            activity.updateLoadingProgress(mapped, label);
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
