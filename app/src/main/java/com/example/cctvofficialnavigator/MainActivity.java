package com.example.cctvofficialnavigator;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.UiModeManager;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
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
import android.widget.HorizontalScrollView;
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

import org.json.JSONArray;
import org.json.JSONTokener;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Remote-first & touch-friendly Android TV live broadcast player for official China broadcast pages.
 *
 * v2.2.1 architecture:
 * - Dual-engine playback: WebView fullscreen (CCTV / Yangshipin WASM / Shanghai / Guangxi WebGL)
 *   + native ExoPlayer TextureView (Yangshipin clean HLS / Guangdong / Zhejiang / Fujian / Hebei / Shanxi).
 * - Dual-source official failover for major CCTV channels (Yangshipin 1080P <-> CCTV.com) with
 *   instant copyright-block detection and manual line switching.
 * - Full-lifecycle ExoPlayer self-healing (token expiry / STATE_ENDED / buffering watchdog).
 * - Debounced rapid channel zapping, favorites drawer with regional grouping, 3-mode aspect ratio,
 *   touch quick-control bar, and interactive recovery actions on timeout/error.
 */
public final class MainActivity extends Activity {
    private static final String TAG = "CCTV-TV";
    private static final String PREFS_NAME = "cctv_box_prefs";
    private static final String KEY_LAST_CHANNEL_INDEX = "last_channel_index";
    private static final String KEY_LAST_CHANNEL_URL = "last_channel_url";
    private static final String KEY_FAVORITE_URLS = "favorite_channel_urls_v1";
    private static final String KEY_ASPECT_MODE = "aspect_mode_v1";
    private static final String KEY_REVERSE_UP_DOWN = "reverse_up_down_v1";
    private static final String SAVED_CHANNEL_INDEX = "channel_index";

    private static final long CHANNEL_HINT_DURATION_MS = 2800L;
    private static final long STATUS_HINT_DURATION_MS = 2400L;
    private static final long DRAWER_AUTO_HIDE_MS = 9000L;
    private static final long CONTROL_BAR_AUTO_HIDE_MS = 5000L;
    private static final long LOADING_MAX_WAIT_MS = 6500L;
    private static final long DOUBLE_BACK_EXIT_MS = 2000L;
    private static final long CHANNEL_ZAP_DEBOUNCE_MS = 420L;
    private static final long EXO_BUFFER_WATCHDOG_MS = 16000L;
    private static final long EXO_BACKGROUND_RESYNC_MS = 8000L;
    private static final int DRAWER_PAGE_STEP = 7;

    private static final int ASPECT_FIT = 0;      // 自适应 (contain)
    private static final int ASPECT_CROP = 1;     // 铺满裁边 (cover)
    private static final int ASPECT_STRETCH = 2;  // 全屏拉伸 (fill)

    private static final String CAT_FAVORITES = "收藏";
    private static final String CAT_ALL = "全部";
    private static final String[] DRAWER_CATEGORIES = {
            CAT_FAVORITES, CAT_ALL, Channel.CAT_CCTV, Channel.CAT_WEISHI, Channel.CAT_LOCAL
    };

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
            "        try{" +
            "          vs[j].muted=false;vs[j].volume=1;" +
            "          var fp=vs[j].play();" +
            "          if(fp&&fp.catch){" +
            "            (function(vid){" +
            "              fp.catch(function(){try{vid.muted=true;var p2=vid.play();if(p2&&p2.then){p2.then(function(){setTimeout(function(){try{vid.muted=false;vid.volume=1;}catch(e){}},350);}).catch(function(){});}}catch(e){}});" +
            "            })(vs[j]);" +
            "          }" +
            "        }catch(e){}" +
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
            "    var fitMode=window.__cctvFitMode||'contain';" +
            "    var hasPlayingVideo=false;" +
            "    for(var vi=0;vi<vs2.length;vi++){" +
            "      try{" +
            "        var vv=vs2[vi];" +
            "        if(!vv.paused&&vv.videoWidth>0)hasPlayingVideo=true;" +
            "        if(!vv.__cctvStyled||vv.style.position!=='relative'||vv.__cctvAppliedFit!==fitMode){" +
            "          vv.__cctvStyled=1;vv.__cctvAppliedFit=fitMode;" +
            "          vv.style.setProperty('position','relative','important');" +
            "          vv.style.setProperty('width','100%','important');vv.style.setProperty('height','100%','important');" +
            "          vv.style.setProperty('min-width','100%','important');vv.style.setProperty('min-height','100%','important');" +
            "          vv.style.setProperty('max-width','none','important');vv.style.setProperty('max-height','none','important');" +
            "          vv.style.setProperty('left','0','important');vv.style.setProperty('top','0','important');" +
            "          vv.style.setProperty('object-fit',fitMode,'important');" +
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

    // 原生换台加载遮罩 + 失败可操作恢复栏
    private FrameLayout loadingOverlay;
    private TextView loadingChannelBadge;
    private TextView loadingChannelName;
    private ProgressBar loadingProgressBar;
    private ProgressBar loadingSpinner;
    private TextView loadingStatusText;
    private TextView loadingControlsHint;
    private LinearLayout loadingActionBar;
    private TextView[] loadingActionButtons;
    private int selectedLoadingActionIndex = 0;
    private boolean loadingOverlayVisible = false;
    private boolean loadingActionBarVisible = false;
    private int currentLoadingProgress = 0;

    // 左上角频道胶囊卡片
    private LinearLayout channelHintBox;
    private TextView channelHintNum;
    private TextView channelHint;
    private TextView channelHintSub;
    private String lastKnownQualityLabel = "高清直播";

    // 右上角状态反馈胶囊
    private TextView progressHint;

    // 底部极简快捷控制栏（手势点击中/右区域 或 遥控器菜单键呼出）
    private HorizontalScrollView quickControlContainer;
    private LinearLayout quickControlBar;
    private TextView btnCtrlChannels;
    private TextView btnCtrlPrev;
    private TextView btnCtrlNext;
    private TextView btnCtrlLast;
    private TextView btnCtrlReload;
    private TextView btnCtrlSource;
    private TextView btnCtrlFav;
    private TextView btnCtrlAspect;
    private TextView btnCtrlKeyDir;
    private TextView[] controlButtons;
    private boolean controlBarVisible = false;
    private boolean controlBarKeyboardNav = false;
    private int selectedControlIndex = 0;

    // 双官方源线路状态（15 套央视频道支持 央视频 1080P <-> 央视网 自动/手动切换）
    private boolean usingBackupSource = false;
    private boolean backupAutoTried = false;

    // 左侧频道列表抽屉
    private LinearLayout channelDrawer;
    private TextView channelDrawerCount;
    private LinearLayout channelCategoryTabs;
    private ScrollView channelListScroll;
    private LinearLayout channelListItems;
    private TextView channelDrawerHint;
    private int selectedCategoryIndex = 1; // 默认「全部」
    private final List<Integer> visibleDrawerIndices = new ArrayList<>();
    private final List<LinearLayout> visibleDrawerRows = new ArrayList<>();
    private int selectedListIndex = 0;
    private int lastHighlightedListIndex = -1;
    private boolean channelListVisible = false;
    private boolean drawerOkLongPressed = false;
    private boolean drawerOkDownSeen = false;
    private boolean fullscreenOkLongPressed = false;
    private boolean fullscreenOkDownSeen = false;

    // 居中数字直跳卡片
    private LinearLayout numberInputBox;
    private TextView numberInputHint;
    private TextView numberInputPreview;

    // 频道与偏好状态
    private int channelIndex = 0;
    private int previewChannelIndex = -1;
    private int lastCommittedChannelIndex = -1;
    private int previousChannelIndex = -1;
    private int channelSwitchCount = 0;
    private int aspectMode = ASPECT_FIT;
    private boolean reverseUpDown = false;
    private boolean isTvDevice = false;
    private boolean useLargeTvUi = false;
    private long lastBackPressTimeMs = 0L;
    private final Set<String> favoriteUrls = new LinkedHashSet<>();

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable hideChannelHint = () -> fadeOutView(channelHintBox, 240L);
    private final Runnable hideProgressHint = () -> fadeOutView(progressHint, 200L);
    private final Runnable autoHideDrawerRunnable = this::hideChannelList;
    private final Runnable autoHideControlBarRunnable = this::hideQuickControlBar;
    private Runnable loadingFallbackRunnable;
    private Runnable netErrorRetryRunnable;
    private Runnable pendingZapRunnable;
    private Runnable exoBufferWatchdogRunnable;
    private Runnable exoRecoveryRunnable;
    private Runnable drawerOkLongPressRunnable;
    private Runnable fullscreenOkLongPressRunnable;

    private GestureDetector gestureDetector;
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
    private int exoRecoveryCount = 0;
    private static final int MAX_EXO_RECOVERY = 3;
    private int redirectRetryCount = 0;
    private static final int MAX_REDIRECT_RETRY = 3;
    private long exoPausedAtMs = 0L;

    private volatile boolean pausedByLifecycle = false;

    // HTML5 全屏自定义视图（仅被动兼容网页自身全屏回调）
    private View customFullscreenView;
    private WebChromeClient.CustomViewCallback customFullscreenCallback;

    private volatile String expectedOfficialUrl;

    // ExoPlayer 原生播放器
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

        isTvDevice = detectTvDevice();
        Configuration cfg = getResources().getConfiguration();
        useLargeTvUi = isTvDevice || cfg.screenWidthDp >= 820;
        setContentView(R.layout.activity_main);
        bindViews();
        loadPersistedPreferences(savedInstanceState);
        setupActionButtons();
        applyAdaptiveHintsAndSizing();

        rootContainer.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if ((r - l) != (or - ol) || (b - t) != (ob - ot)) {
                updateExoPlayerViewTransform();
            }
        });

        setupGestureDetector();
        configureWebView();
        enterImmersiveMode();
        commitLoadChannel(channelIndex, false, null);
    }

    private boolean detectTvDevice() {
        try {
            UiModeManager uiModeManager = (UiModeManager) getSystemService(UI_MODE_SERVICE);
            if (uiModeManager != null
                    && uiModeManager.getCurrentModeType() == Configuration.UI_MODE_TYPE_TELEVISION) {
                return true;
            }
            PackageManager pm = getPackageManager();
            if (pm != null && (pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
                    || pm.hasSystemFeature(PackageManager.FEATURE_TELEVISION))) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private void bindViews() {
        rootContainer = findViewById(R.id.root_container);
        webView = findViewById(R.id.live_web_view);
        webView.setBackgroundColor(Color.BLACK);

        loadingOverlay = findViewById(R.id.loading_overlay);
        loadingChannelBadge = findViewById(R.id.loading_channel_badge);
        loadingChannelName = findViewById(R.id.loading_channel_name);
        loadingProgressBar = findViewById(R.id.loading_progress_bar);
        loadingSpinner = findViewById(R.id.loading_spinner);
        loadingStatusText = findViewById(R.id.loading_status_text);
        loadingControlsHint = findViewById(R.id.loading_controls_hint);
        loadingActionBar = findViewById(R.id.loading_action_bar);
        loadingActionButtons = new TextView[] {
                findViewById(R.id.btn_loading_retry),
                findViewById(R.id.btn_loading_switch_src),
                findViewById(R.id.btn_loading_last),
                findViewById(R.id.btn_loading_next)
        };

        channelHintBox = findViewById(R.id.channel_hint_box);
        channelHintNum = findViewById(R.id.channel_hint_num);
        channelHint = findViewById(R.id.channel_hint);
        channelHintSub = findViewById(R.id.channel_hint_sub);
        progressHint = findViewById(R.id.progress_hint);

        quickControlContainer = findViewById(R.id.quick_control_container);
        quickControlBar = findViewById(R.id.quick_control_bar);
        btnCtrlReload = findViewById(R.id.btn_ctrl_reload);
        btnCtrlSource = findViewById(R.id.btn_ctrl_source);
        btnCtrlChannels = findViewById(R.id.btn_ctrl_channels);
        btnCtrlLast = findViewById(R.id.btn_ctrl_last);
        btnCtrlFav = findViewById(R.id.btn_ctrl_fav);
        btnCtrlAspect = findViewById(R.id.btn_ctrl_aspect);
        btnCtrlKeyDir = findViewById(R.id.btn_ctrl_keydir);
        btnCtrlPrev = findViewById(R.id.btn_ctrl_prev);
        btnCtrlNext = findViewById(R.id.btn_ctrl_next);
        controlButtons = new TextView[] {
                btnCtrlReload, btnCtrlSource, btnCtrlChannels, btnCtrlLast, btnCtrlFav,
                btnCtrlAspect, btnCtrlKeyDir, btnCtrlPrev, btnCtrlNext
        };

        channelDrawer = findViewById(R.id.channel_drawer);
        channelDrawerCount = findViewById(R.id.channel_drawer_count);
        channelCategoryTabs = findViewById(R.id.channel_category_tabs);
        channelListScroll = findViewById(R.id.channel_list_scroll);
        channelListItems = findViewById(R.id.channel_list_items);
        channelDrawerHint = findViewById(R.id.channel_drawer_hint);

        numberInputBox = findViewById(R.id.number_input_box);
        numberInputHint = findViewById(R.id.number_input_hint);
        numberInputPreview = findViewById(R.id.number_input_preview);
    }

    private void loadPersistedPreferences(Bundle savedInstanceState) {
        buildSortedChannelList();
        channelDrawerCount.setText("共 " + sortedChannelIndices.size() + " 套");

        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        aspectMode = prefs.getInt(KEY_ASPECT_MODE, ASPECT_FIT);
        if (aspectMode < ASPECT_FIT || aspectMode > ASPECT_STRETCH) {
            aspectMode = ASPECT_FIT;
        }
        reverseUpDown = prefs.getBoolean(KEY_REVERSE_UP_DOWN, false);

        // 加载收藏频道列表（按 officialUrl 持久化，增删频道永不串台）
        favoriteUrls.clear();
        String favJson = prefs.getString(KEY_FAVORITE_URLS, null);
        if (favJson != null && !favJson.isEmpty()) {
            try {
                JSONArray arr = new JSONArray(favJson);
                for (int i = 0; i < arr.length(); i++) {
                    String u = arr.optString(i, "");
                    if (!u.isEmpty()) favoriteUrls.add(u);
                }
            } catch (Throwable ignored) {
            }
        }

        // 恢复上次观看频道：优先 savedInstanceState，其次 officialUrl，最后兼容旧版数组下标
        if (savedInstanceState != null) {
            channelIndex = normalizeChannelIndex(savedInstanceState.getInt(SAVED_CHANNEL_INDEX, 0));
        } else {
            String lastUrl = prefs.getString(KEY_LAST_CHANNEL_URL, null);
            int byUrl = findChannelIndexByUrl(lastUrl);
            if (byUrl >= 0) {
                channelIndex = byUrl;
            } else {
                channelIndex = normalizeChannelIndex(prefs.getInt(KEY_LAST_CHANNEL_INDEX, 0));
            }
        }
    }

    private static boolean matchesChannelUrl(Channel ch, String url) {
        if (ch == null || url == null || url.isEmpty()) return false;
        return url.equals(ch.officialUrl) || (ch.hasBackup() && url.equals(ch.backupUrl));
    }

    private int findChannelIndexByUrl(String url) {
        if (url == null || url.isEmpty()) return -1;
        for (int i = 0; i < ChannelCatalog.CHANNELS.size(); i++) {
            if (matchesChannelUrl(ChannelCatalog.CHANNELS.get(i), url)) return i;
        }
        return -1;
    }

    private int normalizeChannelIndex(int idx) {
        int count = ChannelCatalog.CHANNELS.size();
        return ((idx % count) + count) % count;
    }

    private void saveFavorites() {
        JSONArray arr = new JSONArray();
        for (String u : favoriteUrls) arr.put(u);
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .edit()
                .putString(KEY_FAVORITE_URLS, arr.toString())
                .apply();
    }

    private void applyAdaptiveHintsAndSizing() {
        if (useLargeTvUi && channelDrawer != null) {
            ViewGroup.LayoutParams lp = channelDrawer.getLayoutParams();
            if (lp != null) {
                lp.width = dpToPx(388);
                channelDrawer.setLayoutParams(lp);
            }
        }
        if (isTvDevice) {
            loadingControlsHint.setText("▲ ▼ 换台    OK 频道列表    ▶ / 长按OK 快捷栏    ◀ 回看上台    0-9 数字直跳");
            channelDrawerHint.setText("◀▶ 分类   ▲▼ 选台   OK 播放   长按OK/菜单 收藏   返回 关闭");
        } else {
            loadingControlsHint.setText("上下滑动换台    点左侧打开频道列表    点中右侧呼出控制栏    双击刷新");
            channelDrawerHint.setText("点击分类切换   点击频道播放   点击右侧 ☆ 收藏常看频道");
        }
    }

    private void toggleReverseUpDown() {
        reverseUpDown = !reverseUpDown;
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_REVERSE_UP_DOWN, reverseUpDown)
                .apply();
        showStatusToast(reverseUpDown ? "换台按键：▲ 下一台 / ▼ 上一台" : "换台按键：▲ 上一台 / ▼ 下一台");
    }

    private void setupActionButtons() {
        loadingActionButtons[0].setOnClickListener(v -> reloadCurrentChannel());
        loadingActionButtons[1].setOnClickListener(v -> switchChannelSource(false, null, null));
        loadingActionButtons[2].setOnClickListener(v -> switchToPreviousChannel());
        loadingActionButtons[3].setOnClickListener(v -> switchRelativeChannelImmediate(1));

        btnCtrlReload.setOnClickListener(v -> {
            hideQuickControlBar();
            reloadCurrentChannel();
        });
        btnCtrlSource.setOnClickListener(v -> {
            hideQuickControlBar();
            switchChannelSource(false, null, null);
        });
        btnCtrlChannels.setOnClickListener(v -> {
            hideQuickControlBar();
            showChannelList();
        });
        btnCtrlLast.setOnClickListener(v -> {
            hideQuickControlBar();
            switchToPreviousChannel();
        });
        btnCtrlFav.setOnClickListener(v -> {
            toggleFavoriteForIndex(channelIndex);
            refreshQuickControlLabels();
            resetControlBarAutoHide();
        });
        btnCtrlAspect.setOnClickListener(v -> {
            cycleAspectMode();
            refreshQuickControlLabels();
            resetControlBarAutoHide();
        });
        btnCtrlKeyDir.setOnClickListener(v -> {
            toggleReverseUpDown();
            refreshQuickControlLabels();
            resetControlBarAutoHide();
        });
        btnCtrlPrev.setOnClickListener(v -> {
            hideQuickControlBar();
            switchRelativeChannelDebounced(-1);
        });
        btnCtrlNext.setOnClickListener(v -> {
            hideQuickControlBar();
            switchRelativeChannelDebounced(1);
        });
    }

    private void setupGestureDetector() {
        gestureDetector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            private static final int SWIPE_THRESHOLD = 95;
            private static final int SWIPE_VELOCITY_THRESHOLD = 100;

            @Override
            public boolean onSingleTapConfirmed(MotionEvent e) {
                if (channelListVisible) return false;
                if (controlBarVisible) {
                    hideQuickControlBar();
                    return true;
                }
                int width = rootContainer != null ? rootContainer.getWidth() : 0;
                if (width > 0 && e.getX() < width * 0.33f) {
                    showChannelList();
                } else {
                    showQuickControlBar(false);
                }
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                if (channelListVisible) return false;
                hideQuickControlBar();
                reloadCurrentChannel();
                return true;
            }

            @Override
            public boolean onFling(MotionEvent e1, MotionEvent e2, float velocityX, float velocityY) {
                if (channelListVisible || e1 == null || e2 == null) return false;
                float diffY = e2.getY() - e1.getY();
                float diffX = e2.getX() - e1.getX();
                if (Math.abs(diffY) > Math.abs(diffX)
                        && Math.abs(diffY) > SWIPE_THRESHOLD
                        && Math.abs(velocityY) > SWIPE_VELOCITY_THRESHOLD) {
                    hideQuickControlBar();
                    if (diffY < 0) {
                        switchRelativeChannelDebounced(1);
                    } else {
                        switchRelativeChannelDebounced(-1);
                    }
                    return true;
                }
                return false;
            }
        });
    }

    // ==================== 画面比例三档切换 ====================

    private String getAspectCssValue() {
        switch (aspectMode) {
            case ASPECT_CROP: return "cover";
            case ASPECT_STRETCH: return "fill";
            default: return "contain";
        }
    }

    private String getAspectModeName() {
        switch (aspectMode) {
            case ASPECT_CROP: return "铺满";
            case ASPECT_STRETCH: return "拉伸";
            default: return "自适应";
        }
    }

    private void cycleAspectMode() {
        aspectMode = (aspectMode + 1) % 3;
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .edit()
                .putInt(KEY_ASPECT_MODE, aspectMode)
                .apply();
        applyAspectModeToActivePlayer();
        if (channelHintBox.getVisibility() == View.VISIBLE) {
            channelHintSub.setText(buildChannelSubtitle(lastKnownQualityLabel, true));
        }
        showStatusToast("画面比例：" + getAspectModeName());
    }

    private String buildChannelSubtitle(String qualityLabel, boolean includeAspect) {
        String base = (qualityLabel != null && !qualityLabel.isEmpty()) ? qualityLabel : "高清直播";
        Channel ch = ChannelCatalog.CHANNELS.get(channelIndex);
        StringBuilder sb = new StringBuilder(base);
        if (ch.hasBackup()) {
            sb.append("  ").append(Channel.describeSource(ch.getActiveUrl(usingBackupSource)));
        }
        if (includeAspect) {
            sb.append("  ").append(getAspectModeName());
        }
        return sb.toString();
    }

    private void applyAspectModeToActivePlayer() {
        if (exoPlayerActive) {
            updateExoPlayerViewTransform();
        }
        if (webView != null && !isDestroyed && !exoPlayerActive) {
            applyWebViewAspectMode(webView);
        }
    }

    private void applyWebViewAspectMode(WebView view) {
        if (view == null || isDestroyed) return;
        String fit = getAspectCssValue();
        String js =
                "(function(){" +
                "  window.__cctvFitMode='" + fit + "';" +
                "  var parent=document.head||document.documentElement;" +
                "  if(parent){" +
                "    var sid='cctv-aspect-style';" +
                "    var st=document.getElementById(sid);" +
                "    if(!st){st=document.createElement('style');st.id=sid;parent.appendChild(st);}" +
                "    st.textContent='video,#h5player_player,video[id^=myvideo],#dhc-canvas canvas{object-fit:" + fit + "!important;}';" +
                "  }" +
                "  var nodes=document.querySelectorAll('video,#dhc-canvas canvas');" +
                "  for(var i=0;i<nodes.length;i++){" +
                "    try{nodes[i].style.setProperty('object-fit','" + fit + "','important');nodes[i].__cctvAppliedFit='" + fit + "';}catch(e){}" +
                "  }" +
                "})()";
        try {
            view.evaluateJavascript(js, null);
        } catch (Throwable ignored) {
        }
    }

    // ==================== 收藏频道管理 ====================

    private boolean isFavoriteChannel(int origIdx) {
        if (origIdx < 0 || origIdx >= ChannelCatalog.CHANNELS.size()) return false;
        Channel ch = ChannelCatalog.CHANNELS.get(origIdx);
        return favoriteUrls.contains(ch.officialUrl)
                || (ch.hasBackup() && favoriteUrls.contains(ch.backupUrl));
    }

    private void toggleFavoriteForIndex(int origIdx) {
        if (origIdx < 0 || origIdx >= ChannelCatalog.CHANNELS.size()) return;
        Channel ch = ChannelCatalog.CHANNELS.get(origIdx);
        boolean added;
        if (isFavoriteChannel(origIdx)) {
            favoriteUrls.remove(ch.officialUrl);
            if (ch.hasBackup()) favoriteUrls.remove(ch.backupUrl);
            added = false;
        } else {
            favoriteUrls.add(ch.officialUrl);
            added = true;
        }
        saveFavorites();
        showStatusToast(added ? ("已收藏 " + ch.name) : ("已取消收藏 " + ch.name));
        if (channelListVisible) {
            int prevPos = selectedListIndex;
            rebuildDrawerListItems(false);
            if (visibleDrawerIndices.isEmpty()) {
                selectedListIndex = 0;
            } else {
                selectedListIndex = Math.max(0, Math.min(prevPos, visibleDrawerIndices.size() - 1));
            }
            updateListHighlight(false);
        }
    }

    // ==================== 底部极简快捷控制栏 ====================

    private void refreshQuickControlLabels() {
        Channel ch = ChannelCatalog.CHANNELS.get(channelIndex);
        if (btnCtrlSource != null) {
            if (ch.hasBackup()) {
                btnCtrlSource.setText("线路 " + Channel.describeSource(ch.getActiveUrl(usingBackupSource)));
                btnCtrlSource.setVisibility(View.VISIBLE);
            } else {
                btnCtrlSource.setVisibility(View.GONE);
            }
        }
        boolean fav = isFavoriteChannel(channelIndex);
        btnCtrlFav.setText(fav ? "★ 已收藏" : "☆ 收藏");
        btnCtrlAspect.setText("比例 " + getAspectModeName());
        btnCtrlKeyDir.setText(reverseUpDown ? "按键 ▲加▼减" : "按键 ▲减▼加");
        btnCtrlLast.setAlpha((previousChannelIndex >= 0 && previousChannelIndex != channelIndex) ? 1f : 0.55f);
    }

    private void moveControlBarSelection(int delta) {
        if (!controlBarVisible || controlButtons == null) return;
        controlBarKeyboardNav = true;
        int n = controlButtons.length;
        for (int step = 0; step < n; step++) {
            selectedControlIndex = ((selectedControlIndex + delta) % n + n) % n;
            if (controlButtons[selectedControlIndex].getVisibility() == View.VISIBLE) break;
        }
        updateControlBarHighlight();
        resetControlBarAutoHide();
    }

    private void updateControlBarHighlight() {
        if (controlButtons == null) return;
        for (int i = 0; i < controlButtons.length; i++) {
            TextView btn = controlButtons[i];
            if (btn.getVisibility() != View.VISIBLE) continue;
            if (i == selectedControlIndex && controlBarKeyboardNav) {
                btn.setBackgroundResource(R.drawable.bg_channel_item_selected);
                btn.setTextColor(Color.parseColor("#FF0B0F19"));
                btn.setTypeface(null, Typeface.BOLD);
                final TextView targetBtn = btn;
                quickControlContainer.post(() -> {
                    int targetX = Math.max(0, targetBtn.getLeft() - dpToPx(36));
                    quickControlContainer.smoothScrollTo(targetX, 0);
                });
            } else {
                btn.setBackgroundResource(R.drawable.bg_action_btn);
                boolean isFavActive = (btn == btnCtrlFav && isFavoriteChannel(channelIndex));
                btn.setTextColor(isFavActive ? Color.parseColor("#FFFBBF24") : Color.WHITE);
                btn.setTypeface(null, isFavActive ? Typeface.BOLD : Typeface.NORMAL);
            }
        }
    }

    private void showQuickControlBar(boolean fromKeyboard) {
        if (channelListVisible) hideChannelList();
        refreshQuickControlLabels();
        selectedControlIndex = 0;
        controlBarKeyboardNav = fromKeyboard || isTvDevice;
        updateControlBarHighlight();

        quickControlContainer.animate().cancel();
        quickControlContainer.setAlpha(0f);
        quickControlContainer.setTranslationY(dpToPx(14));
        quickControlContainer.setVisibility(View.VISIBLE);
        quickControlContainer.animate().alpha(1f).translationY(0f).setDuration(160L).start();
        controlBarVisible = true;
        resetControlBarAutoHide();

        // 同步在左上角柔和展示当前频道信息胶囊
        if (!loadingOverlayVisible) {
            Channel ch = ChannelCatalog.CHANNELS.get(channelIndex);
            showChannelHint(ch.name, getDisplayNumberForIndex(channelIndex),
                    buildChannelSubtitle(lastKnownQualityLabel, true));
        }
    }

    private void hideQuickControlBar() {
        handler.removeCallbacks(autoHideControlBarRunnable);
        if (!controlBarVisible) return;
        controlBarVisible = false;
        quickControlContainer.animate().cancel();
        quickControlContainer.animate()
                .alpha(0f)
                .translationY(dpToPx(12))
                .setDuration(130L)
                .withEndAction(() -> {
                    quickControlContainer.setVisibility(View.GONE);
                    quickControlContainer.setAlpha(1f);
                    quickControlContainer.setTranslationY(0f);
                })
                .start();
    }

    private void resetControlBarAutoHide() {
        handler.removeCallbacks(autoHideControlBarRunnable);
        if (controlBarVisible) {
            handler.postDelayed(autoHideControlBarRunnable, CONTROL_BAR_AUTO_HIDE_MS);
        }
    }

    // ==================== 加载遮罩与超时可操作恢复栏 ====================

    private void showLoadingActionBar() {
        if (!loadingOverlayVisible || isDestroyed) return;
        loadingActionBarVisible = true;
        selectedLoadingActionIndex = 0;
        Channel ch = ChannelCatalog.CHANNELS.get(channelIndex);
        if (ch.hasBackup()) {
            String otherSrc = Channel.describeSource(ch.getActiveUrl(!usingBackupSource));
            loadingActionButtons[1].setText("切换" + otherSrc);
            loadingActionButtons[1].setVisibility(View.VISIBLE);
        } else {
            loadingActionButtons[1].setVisibility(View.GONE);
        }
        loadingActionButtons[2].setVisibility(
                (previousChannelIndex >= 0 && previousChannelIndex != channelIndex) ? View.VISIBLE : View.GONE);
        loadingActionBar.animate().cancel();
        loadingActionBar.setAlpha(0f);
        loadingActionBar.setVisibility(View.VISIBLE);
        loadingActionBar.animate().alpha(1f).setDuration(180L).start();
        updateLoadingActionHighlight();
    }

    private void hideLoadingActionBar() {
        loadingActionBarVisible = false;
        loadingActionBar.animate().cancel();
        loadingActionBar.setVisibility(View.GONE);
        loadingActionBar.setAlpha(1f);
    }

    private void updateLoadingActionHighlight() {
        for (int i = 0; i < loadingActionButtons.length; i++) {
            TextView btn = loadingActionButtons[i];
            if (btn.getVisibility() != View.VISIBLE) continue;
            if (i == selectedLoadingActionIndex) {
                btn.setBackgroundResource(R.drawable.bg_action_btn_primary);
                btn.setTextColor(Color.parseColor("#FF0B0F19"));
                btn.setTypeface(null, Typeface.BOLD);
            } else {
                btn.setBackgroundResource(R.drawable.bg_action_btn);
                btn.setTextColor(Color.WHITE);
                btn.setTypeface(null, Typeface.NORMAL);
            }
        }
    }

    private void moveLoadingActionSelection(int delta) {
        if (!loadingActionBarVisible) return;
        int n = loadingActionButtons.length;
        for (int step = 0; step < n; step++) {
            selectedLoadingActionIndex = ((selectedLoadingActionIndex + delta) % n + n) % n;
            if (loadingActionButtons[selectedLoadingActionIndex].getVisibility() == View.VISIBLE) break;
        }
        updateLoadingActionHighlight();
    }

    /**
     * JS -> Android 桥接：视频首帧或广西台 WebGL 画布就绪后通知原生层淡出加载遮罩，
     * 并在首帧阶段检测到硬件解码绿屏帧时静默重载恢复。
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
                if (isDestroyed || gen != loadGeneration || exoPlayerActive || !loadingOverlayVisible) return;
                Log.w(TAG, "[GREEN_FRAME_RECOVERY] 检测到解码绿屏帧 (gen=" + gen
                        + ", retry=" + autoReloadCount + "/" + MAX_AUTO_RELOAD + ")");
                if (autoReloadCount < MAX_AUTO_RELOAD && expectedOfficialUrl != null) {
                    triggerChannelAutoRetry(gen, "正在优化视频解码...");
                } else {
                    dismissLoadingOverlay(gen, "高清直播");
                }
            });
        }

        @JavascriptInterface
        public void onOfficialRestricted(final int gen, final String reason) {
            handler.post(() -> {
                if (isDestroyed || pausedByLifecycle || gen != loadGeneration || exoPlayerActive) return;
                Channel ch = ChannelCatalog.CHANNELS.get(channelIndex);
                String curSrc = Channel.describeSource(ch.getActiveUrl(usingBackupSource));
                Log.w(TAG, "[OFFICIAL_RESTRICTED] " + ch.name + " (" + curSrc + ") reason=" + reason
                        + " hasBackup=" + ch.hasBackup() + " backupAutoTried=" + backupAutoTried);
                if (ch.hasBackup() && !backupAutoTried) {
                    backupAutoTried = true;
                    String newSrc = Channel.describeSource(ch.getActiveUrl(!usingBackupSource));
                    switchChannelSource(true,
                            curSrc + "该时段受限，正在切换" + newSrc + "源...",
                            curSrc + "当前时段版权受限，已自动切换" + newSrc);
                    return;
                }
                cancelPendingChecks();
                if (loadingFallbackRunnable != null) {
                    handler.removeCallbacks(loadingFallbackRunnable);
                    loadingFallbackRunnable = null;
                }
                if (netErrorRetryRunnable != null) {
                    handler.removeCallbacks(netErrorRetryRunnable);
                    netErrorRetryRunnable = null;
                }
                if (loadingOverlayVisible) {
                    loadingSpinner.setVisibility(View.GONE);
                    loadingStatusText.setText("当前时段受官方版权限制，暂不可播");
                    showLoadingActionBar();
                } else {
                    showStatusToast("当前时段受官方版权限制，暂不可播");
                }
            });
        }
    }

    private static String formatQualityLabel(int vw, int vh, boolean nativeExo) {
        String prefix = nativeExo ? "原生硬解 " : "";
        if (vh >= 2000 || vw >= 3600) return prefix + "4K 超高清";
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

    private void showLoadingOverlay(Channel channel, int displayNum, String initialStatus) {
        if (loadingFallbackRunnable != null) {
            handler.removeCallbacks(loadingFallbackRunnable);
            loadingFallbackRunnable = null;
        }
        hideLoadingActionBar();
        loadingOverlay.animate().cancel();
        loadingOverlay.setAlpha(1f);
        loadingOverlay.setVisibility(View.VISIBLE);
        loadingOverlayVisible = true;
        currentLoadingProgress = 16;

        loadingChannelBadge.setText(String.format(Locale.ROOT, "CH %02d", displayNum));
        loadingChannelName.setText(channel.name);
        loadingProgressBar.setProgress(currentLoadingProgress);
        loadingSpinner.setVisibility(View.VISIBLE);
        loadingStatusText.setText(initialStatus != null ? initialStatus : "正在连接官方直播信号...");
    }

    private void scheduleLoadingOverlayFallback(final int gen) {
        if (loadingFallbackRunnable != null) {
            handler.removeCallbacks(loadingFallbackRunnable);
        }
        loadingFallbackRunnable = () -> {
            if (isDestroyed || pausedByLifecycle || gen != loadGeneration || !loadingOverlayVisible
                    || mainFrameErrorGen == gen) return;
            if (committedGeneration != gen) {
                loadingStatusText.setText("信号连接较慢，正在重连官方直播...");
            } else {
                webView.evaluateJavascript(
                        "(function(){" +
                        "  var v=document.querySelector('video[id^=myvideo]')||document.querySelector('.video-js video')||document.getElementById('h5player_player')||document.getElementById('cctv-hls-player')||document.querySelector('video');" +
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
                    Channel ch = ChannelCatalog.CHANNELS.get(channelIndex);
                    if (ch.hasBackup() && !backupAutoTried) {
                        backupAutoTried = true;
                        String oldSrc = Channel.describeSource(ch.getActiveUrl(usingBackupSource));
                        String newSrc = Channel.describeSource(ch.getActiveUrl(!usingBackupSource));
                        Log.w(TAG, "[TIMEOUT_FAILOVER] " + ch.name + " " + oldSrc + " 响应超时 -> 自动切换 " + newSrc);
                        switchChannelSource(true,
                                oldSrc + "响应超时，正在切换" + newSrc + "源...",
                                oldSrc + "响应超时，已自动切换" + newSrc);
                        return;
                    }
                    loadingSpinner.setVisibility(View.GONE);
                    loadingStatusText.setText("当前频道信号响应超时（部分时段可能受官方版权限制）");
                    showLoadingActionBar();
                }
            };
            handler.postDelayed(loadingFallbackRunnable, 15000L);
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
        hideLoadingActionBar();
        if (qualitySubtitle != null && !qualitySubtitle.isEmpty()) {
            lastKnownQualityLabel = qualitySubtitle;
        }
        if (loadingOverlayVisible) {
            loadingOverlayVisible = false;
            loadingProgressBar.setProgress(100);
            fadeOutView(loadingOverlay, 240L);
            Channel ch = ChannelCatalog.CHANNELS.get(channelIndex);
            showChannelHint(ch.name, getDisplayNumberForIndex(channelIndex),
                    buildChannelSubtitle(lastKnownQualityLabel, false));
        } else if (qualitySubtitle != null && channelHintBox.getVisibility() == View.VISIBLE) {
            channelHintSub.setText(buildChannelSubtitle(lastKnownQualityLabel, false));
        }
    }

    private void showStatusToast(String message) {
        if (isDestroyed || message == null || message.isEmpty()) return;
        String display = message.length() > 64 ? message.substring(0, 64) : message;
        progressHint.animate().cancel();
        progressHint.setText(display);
        progressHint.setAlpha(0f);
        progressHint.setVisibility(View.VISIBLE);
        progressHint.animate().alpha(1f).setDuration(150L).start();
        handler.removeCallbacks(hideProgressHint);
        handler.postDelayed(hideProgressHint, STATUS_HINT_DURATION_MS);
    }

    // ==================== WebView 配置与拦截 ====================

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
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            settings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        }

        webView.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        try {
            webView.setBackgroundColor(Color.BLACK);
            settings.setSupportZoom(false);
            settings.setBuiltInZoomControls(false);
            webView.setInitialScale(100);
        } catch (Throwable ignored) {
        }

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
                return !isOfficialNavigationUrl(url);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (request == null || request.getUrl() == null) return false;
                if (!request.isForMainFrame()) return false;
                return handleOverrideUrlLoading(request.getUrl().toString());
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
                applyWebViewAspectMode(view);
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
                if (mainFrameErrorGen == loadGeneration || committedGeneration != loadGeneration) {
                    return;
                }
                updateLoadingProgress(80, "正在缓冲高清画面...");
                applyWebViewAspectMode(view);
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
                Log.e(TAG, "NET_ERR: " + errCode + " " + desc + " URL=" + reqUrl);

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
                    handler.postDelayed(netErrorRetryRunnable, 2200L);
                } else if (!pausedByLifecycle && ChannelCatalog.CHANNELS.get(channelIndex).hasBackup() && !backupAutoTried) {
                    Channel ch = ChannelCatalog.CHANNELS.get(channelIndex);
                    backupAutoTried = true;
                    String oldSrc = Channel.describeSource(ch.getActiveUrl(usingBackupSource));
                    String newSrc = Channel.describeSource(ch.getActiveUrl(!usingBackupSource));
                    Log.w(TAG, "[NET_ERR_FAILOVER] " + ch.name + " " + oldSrc + " 网络错误(" + errCode + ") -> 自动切换 " + newSrc);
                    switchChannelSource(true,
                            oldSrc + "连接异常，正在切换" + newSrc + "源...",
                            oldSrc + "连接异常，已自动切换" + newSrc);
                } else if (loadingOverlayVisible) {
                    loadingSpinner.setVisibility(View.GONE);
                    loadingStatusText.setText("网络连接失败 (" + errCode + ")，请选择重试或切换频道");
                    showLoadingActionBar();
                } else {
                    showStatusToast("网络加载失败，按 ▶+OK 或双击刷新重试");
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
        String fit = getAspectCssValue();
        String js =
                "(function(){" +
                "  window.__cctvFitMode='" + fit + "';" +
                "  if(window.__cctvFastLoadingInjected)return;" +
                "  window.__cctvFastLoadingInjected=true;" +
                YSH_HELPERS_JS +
                "  var css=" +
                "    'html,body{width:100%!important;height:100%!important;margin:0!important;padding:0!important;background:#000!important;overflow:hidden!important}'+" +
                "    '.jiemuguanwang18950_zhibo_ind01,.zhibo19629_ind01,.playingVideo{width:100vw!important;height:100vh!important;margin:0!important;padding:0!important;position:absolute!important;left:0!important;top:0!important}'+" +
                "    '.video_left,.video_right_main,.video_flash,.video_box,#player,#player_container,#live_player{width:100vw!important;height:100vh!important;margin:0!important;padding:0!important;position:absolute!important;left:0!important;top:0!important;background:#000!important;border:0!important}'+" +
                "    '#J_prismPlayer,#prismPlayer,#live_prismPlayer,.prism-player,#DivVideo,#player .player-container,#player .coordinator,#dhc-canvas{width:100vw!important;height:100vh!important;margin:0!important;padding:0!important;position:fixed!important;left:0!important;top:0!important;background:#000!important;border:0!important;overflow:visible!important}'+" +
                "    '#dhc-canvas canvas{position:fixed!important;display:block!important;visibility:visible!important;opacity:1!important;left:0!important;top:0!important;width:100vw!important;height:100vh!important;z-index:2147483647!important;object-fit:" + fit + "!important;background:#000!important}'+" +
                "    '#play-box,#videoBox,#playBox,.player-wrap,.live-wrap{width:100vw!important;height:100vh!important;margin:0!important;padding:0!important;position:absolute!important;left:0!important;top:0!important;background:#000!important}'+" +
                "    '#app .container,#app .y-full,#app .y-full-control,#app .y-full-control-btn{width:100vw!important;height:100vh!important;margin:0!important;padding:0!important;position:absolute!important;left:0!important;top:0!important;background:#000!important;border:0!important}'+" +
                "    '.tv-home,.tv,.tv-main,.tv-main-con,.tv-main-con-l,.tv-main-con-l-vid,.tv-home-list,.comPadding,#app,'+" +
                "    '[id^=vodbox],.c-container,.img,.video-con,'+" +
                "    '.video-js,.vjs-fluid,.vjs-big-play-centered,'+" +
                "    'video[id^=myvideo]{width:100vw!important;height:100vh!important;margin:0!important;padding:0!important;position:absolute!important;left:0!important;top:0!important;background:#000!important;border:0!important}'+" +
                "    '#cmgPlayer,.CMGPlayer,#cmg_player,.cmg-player-wrap,.cmgplayer-wrap,.ysp-player,.yspPlayer,.tv-player-wrap,.tv-player-container,.player-main-wrap,.ysp-player-wrap,.ysp-player-box,.txp_container,.txp_video_container{width:100vw!important;height:100vh!important;margin:0!important;padding:0!important;position:absolute!important;left:0!important;top:0!important;background:#000!important;border:0!important}'+" +
                "    'iframe{display:none!important}'+" +
                "    'video,#h5player_player,video[id^=myvideo]{position:fixed!important;display:block!important;visibility:visible!important;opacity:1!important;width:100vw!important;height:100vh!important;min-width:100vw!important;min-height:100vh!important;left:0!important;top:0!important;z-index:999999!important;object-fit:" + fit + "!important;background:#000!important;transform:translateZ(0)!important;backface-visibility:hidden!important}'+" +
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
                "    var p=document.head||document.documentElement;if(!p)return;" +
                "    var s=document.createElement('style');" +
                "    s.id='cctv-tv-style';" +
                "    s.textContent=css;" +
                "    p.appendChild(s);" +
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
     * 自动全屏、优先有声直播（消除 1.2s 开局静音）、持续静音守护，
     * 并在检测到健康视频首帧或广西台 WebGL 画布就绪后通知 CctvBridge 揭开加载遮罩。
     */
    private void injectAutoFullscreen(WebView view, int gen) {
        String fit = getAspectCssValue();
        String js =
                "(function(){" +
                YSH_HELPERS_JS +
                "  window.__cctvFitMode='" + fit + "';" +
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
                "  var lastRestrictScanTs=0;" +
                "  var restrictPhrases=['由于播出安排变更','暂不支持播放该时段','因版权问题','因版权原因','由于版权原因','由于版权限制','受版权限制','版权限制','暂无版权','暂时无法观看','本时段暂不提供','节目暂不支持播放'];" +
                "  function matchRestrictText(txt){" +
                "    if(!txt||txt.length<4)return '';" +
                "    for(var ri=0;ri<restrictPhrases.length;ri++){" +
                "      var kw=restrictPhrases[ri];" +
                "      if(txt.indexOf(kw)>=0)return kw;" +
                "    }" +
                "    if(txt.indexOf('暂不支持播放')>=0&&txt.indexOf('浏览器暂不支持播放')<0)return '暂不支持播放';" +
                "    return '';" +
                "  }" +
                "  function detectOfficialRestriction(v,dhcCanvas){" +
                "    if(window.__cctvReadyNotified===__gen||window.__cctvRestrictNotified===__gen)return;" +
                "    if(document.readyState==='loading')return;" +
                "    if(v&&!v.paused&&v.videoWidth>0&&v.readyState>=2)return;" +
                "    if(dhcCanvas&&dhcCanvas.width>0&&dhcCanvas.height>0)return;" +
                "    var nowR=Date.now();" +
                "    if(nowR-lastRestrictScanTs<700)return;" +
                "    lastRestrictScanTs=nowR;" +
                "    var hit='';" +
                "    try{" +
                "      var bodyTxt=(document.body&&document.body.innerText)||'';" +
                "      hit=matchRestrictText(bodyTxt);" +
                "      if(!hit){" +
                "        var errNodes=document.querySelectorAll('.video-status-tip,.vjs-error .vjs-error-display,.prism-ErrorMessage,.live-tip,[class*=copyright],[class*=error-tip]');" +
                "        for(var ei=0;ei<errNodes.length;ei++){" +
                "          var et=(errNodes[ei].textContent||'').trim();" +
                "          if(et.length>0&&et.length<180){hit=matchRestrictText(et);if(hit)break;}" +
                "        }" +
                "      }" +
                "    }catch(e){}" +
                "    if(hit){" +
                "      window.__cctvRestrictNotified=__gen;" +
                "      try{if(window.CctvBridge&&window.CctvBridge.onOfficialRestricted){window.CctvBridge.onOfficialRestricted(__gen,hit);}}catch(e){}" +
                "    }" +
                "  }" +
                "  function ForceFullscreen(){" +
                "    var isYshPage=!!(window.__ysh&&window.__ysh.is());" +
                "    var fitMode=window.__cctvFitMode||'contain';" +
                "    if(isYshPage){window.__ysh.lockScroll();window.__ysh.fakeClickPlay();window.__ysh.forceVisibleDetach();}" +
                "    var v=document.querySelector('video[id^=myvideo]')" +
                "       || document.querySelector('.video-js video')" +
                "       || document.querySelector('video.video-js')" +
                "       || document.getElementById('h5player_player')" +
                "       || document.getElementById('cctv-hls-player')" +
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
                "        if(v.muted&&(v.__cctvUnmuteAttempts||0)<10){" +
                "          v.__cctvUnmuteAttempts=(v.__cctvUnmuteAttempts||0)+1;" +
                "          try{v.muted=false;v.volume=1;}catch(e){}" +
                "          if(v.__cctvVjsPlayer){try{v.__cctvVjsPlayer.muted(false);}catch(e){}}" +
                "        }" +
                "      }" +
                "      var hasMediaSrc=!!(v.currentSrc||v.src||v.readyState>=1||v.querySelector('source'));" +
                "      var canAutoplay=isYshPage?(hasMediaSrc&&(v.readyState>=1||Date.now()-v.__cctvSeenAt>2000)):hasMediaSrc;" +
                "      try{" +
                "        if(v.paused&&canAutoplay&&!v.__cctvAutoplayStarted){" +
                "          v.__cctvAutoplayStarted=true;" +
                "          try{v.muted=false;v.volume=1;}catch(e){}" +
                "          if(v.__cctvVjsPlayer){try{v.__cctvVjsPlayer.muted(false);}catch(e){}}" +
                "          var pp=v.__cctvVjsPlayer?v.__cctvVjsPlayer.play():v.play();" +
                "          var p2=(pp&&pp.then)?pp:Promise.resolve();" +
                "          p2.catch(function(){" +
                "            try{" +
                "              v.muted=true;" +
                "              var pm=v.__cctvVjsPlayer?v.__cctvVjsPlayer.play():v.play();" +
                "              if(pm&&pm.then){" +
                "                pm.then(function(){" +
                "                  setTimeout(function(){" +
                "                    try{v.muted=false;v.volume=1;}catch(e){}" +
                "                    if(v.__cctvVjsPlayer){try{v.__cctvVjsPlayer.muted(false);}catch(e){}}" +
                "                  },350);" +
                "                }).catch(function(){" +
                "                  v.__cctvAutoplayStarted=false;" +
                "                  var b=document.querySelector('.vjs-big-play-button');if(b){try{b.click();}catch(e2){}}" +
                "                });" +
                "              }" +
                "            }catch(e){v.__cctvAutoplayStarted=false;}" +
                "          });" +
                "        }" +
                "      }catch(e){}" +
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
                "        v.style.setProperty('object-fit',fitMode,'important');" +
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
                "      dhcCanvas.style.setProperty('object-fit',fitMode,'important');" +
                "      dhcCanvas.style.setProperty('background','#000','important');" +
                "      var fc=document.getElementById('flashContent');if(fc)fc.style.display='none';" +
                "      var gxtvDecor=document.querySelectorAll('.Header,.Gxntv_nav,.Gxntv_footer,.Live_list,.Live_box .info,#player .control-bar,#player .prompter');" +
                "      for(var gi=0;gi<gxtvDecor.length;gi++){gxtvDecor[gi].style.display='none';}" +
                "      var ld=document.querySelector('#player .loading-layer');" +
                "      if(dhcCanvas.width>0&&dhcCanvas.height>0&&(!ld||ld.className.indexOf('hidden')>=0)&&!window.__cctvDhcTimerScheduled){" +
                "        window.__cctvDhcTimerScheduled=true;" +
                "        setTimeout(function(){notifyReady(dhcCanvas.width||1280,dhcCanvas.height||720);},260);" +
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
                "    detectOfficialRestriction(v,dhcCanvas);" +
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
                "    var ready=(window.__cctvReadyNotified===__gen);" +
                "    var nextDelay=ready?(count>40?4000:1200):300;" +
                "    if(count<180){window.__cctvAutoFsTimer=setTimeout(loop,nextDelay);}else{window.__cctvAutoFsTimer=null;}" +
                "  }" +
                "  window.__cctvAutoFsTimer=setTimeout(loop,300);" +
                "})()";
        view.evaluateJavascript(js, null);
    }

    private void injectHlsPlayer(String m3u8Url, int gen) {
        Log.i(TAG, "注入 hls.js 播放器, m3u8=" + m3u8Url);
        String safeUrl = m3u8Url.replace("\\", "\\\\").replace("'", "\\'").replace("\n", "").replace("\r", "");
        String fit = getAspectCssValue();
        String js =
                "(function(){" +
                "  if(window.__cctvHlsPlayer)return;" +
                "  window.__cctvHlsPlayer=true;" +
                "  var __gen=" + gen + ";" +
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
                "  video.style.cssText='position:fixed;left:0;top:0;width:100vw;height:100vh;z-index:2147483647;object-fit:" + fit + ";background:#000;';" +
                "  video.autoplay=true;" +
                "  video.playsInline=true;" +
                "  document.body.appendChild(video);" +
                "  function onPlaying(){" +
                "    console.log('[CCTV-HLS] PLAYING');" +
                "    try{if(window.CctvBridge&&window.CctvBridge.onVideoReady){window.CctvBridge.onVideoReady(__gen,video.videoWidth||1280,video.videoHeight||720);}}catch(e){}" +
                "  }" +
                "  video.addEventListener('playing',onPlaying);" +
                "  video.addEventListener('error',function(){console.log('[CCTV-HLS] VIDEO_ERR code='+(video.error?video.error.code:'unknown'));});" +
                "  function startWithHls(){" +
                "    if(!window.Hls||!Hls.isSupported()){" +
                "      video.src=m3u8Url;video.play().catch(function(){});return;" +
                "    }" +
                "    var hls=new Hls({enableWorker:false,lowLatencyMode:true});" +
                "    window.__cctvHlsInstance=hls;" +
                "    hls.loadSource(m3u8Url);" +
                "    hls.attachMedia(video);" +
                "    hls.on(Hls.Events.MANIFEST_PARSED,function(){video.play().catch(function(){});});" +
                "    hls.on(Hls.Events.ERROR,function(e,data){if(data&&data.fatal)console.log('[CCTV-HLS] FATAL: '+data.type+' '+data.details);});" +
                "  }" +
                "  if(window.Hls){startWithHls();return;}" +
                "  var cdns=['https://s4.zstatic.net/ajax/libs/hls.js/1.5.15/hls.min.js','https://cdn.bootcdn.net/ajax/libs/hls.js/1.5.15/hls.min.js'];" +
                "  var ci=0;" +
                "  function tryNextCdn(){" +
                "    if(ci>=cdns.length){video.src=m3u8Url;video.play().catch(function(){});return;}" +
                "    var s=document.createElement('script');" +
                "    s.src=cdns[ci++];" +
                "    s.onload=startWithHls;" +
                "    s.onerror=tryNextCdn;" +
                "    (document.head||document.documentElement).appendChild(s);" +
                "  }" +
                "  tryNextCdn();" +
                "})()";
        webView.evaluateJavascript(js, null);
    }

    // ==================== 极速防抖换台与频道加载 ====================

    private int getRelativeChannelIndexFrom(int baseIdx, int delta) {
        if (sortedChannelIndices == null || sortedChannelIndices.isEmpty()) {
            return normalizeChannelIndex(baseIdx + delta);
        }
        int curPos = sortedChannelIndices.indexOf(baseIdx);
        if (curPos < 0) curPos = 0;
        int count = sortedChannelIndices.size();
        int nextPos = ((curPos + delta) % count + count) % count;
        return sortedChannelIndices.get(nextPos);
    }

    private void cancelZapPreview(boolean showKeepHint) {
        if (pendingZapRunnable != null) {
            handler.removeCallbacks(pendingZapRunnable);
            pendingZapRunnable = null;
        }
        previewChannelIndex = -1;
        if (showKeepHint && !loadingOverlayVisible) {
            Channel cur = ChannelCatalog.CHANNELS.get(channelIndex);
            showChannelHint(cur.name, getDisplayNumberForIndex(channelIndex),
                    "保持当前频道  " + buildChannelSubtitle(lastKnownQualityLabel, false));
        }
    }

    private void confirmZapPreviewImmediately() {
        if (previewChannelIndex < 0) return;
        int targetIdx = previewChannelIndex;
        if (pendingZapRunnable != null) {
            handler.removeCallbacks(pendingZapRunnable);
            pendingZapRunnable = null;
        }
        previewChannelIndex = -1;
        if (targetIdx != channelIndex || loadingOverlayVisible) {
            commitLoadChannel(targetIdx, false, null);
        }
    }

    /**
     * 「零黑屏」连按预览换台：
     * - 正在正常播放时连按 ▲/▼ 或上下滑动：绝不立刻黑屏遮盖当前画面，只在左上角实时滚动预览目标频道；
     *   停手 420ms 后再真正切台，按 OK 可不等 420ms 立即切，按回当前台或按返回则零中断取消；
     * - 正在加载/报错遮罩中换台：直接原地刷新遮罩上的目标频道名并防抖提交。
     */
    private void switchRelativeChannelDebounced(int delta) {
        int baseIdx = previewChannelIndex >= 0 ? previewChannelIndex : channelIndex;
        int nextIdx = getRelativeChannelIndexFrom(baseIdx, delta);
        if (pendingZapRunnable != null) {
            handler.removeCallbacks(pendingZapRunnable);
            pendingZapRunnable = null;
        }
        clearNumberInput();
        hideQuickControlBar();
        if (channelListVisible) hideChannelList();

        // 正常观看时连按又按回了当前正在播的台：直接取消切台，一帧不中断
        if (!loadingOverlayVisible && nextIdx == channelIndex) {
            cancelZapPreview(true);
            return;
        }

        previewChannelIndex = nextIdx;
        Channel previewCh = ChannelCatalog.CHANNELS.get(nextIdx);
        int displayNum = getDisplayNumberForIndex(nextIdx);

        if (loadingOverlayVisible) {
            showLoadingOverlay(previewCh, displayNum, "即将切换至 " + previewCh.name + "...");
        } else {
            showChannelHint(previewCh.name, displayNum,
                    isTvDevice ? "即将切换   OK 立即切   返回 取消" : "松手即切换");
        }

        final int targetIdx = nextIdx;
        pendingZapRunnable = () -> {
            pendingZapRunnable = null;
            previewChannelIndex = -1;
            if (!isDestroyed && (targetIdx != channelIndex || loadingOverlayVisible)) {
                commitLoadChannel(targetIdx, false, null);
            }
        };
        handler.postDelayed(pendingZapRunnable, CHANNEL_ZAP_DEBOUNCE_MS);
    }

    private void switchRelativeChannelImmediate(int delta) {
        int baseIdx = previewChannelIndex >= 0 ? previewChannelIndex : channelIndex;
        int nextIdx = getRelativeChannelIndexFrom(baseIdx, delta);
        commitLoadChannel(nextIdx, false, null);
    }

    private void reloadCurrentChannel() {
        cancelZapPreview(false);
        backupAutoTried = false;
        commitLoadChannel(channelIndex, true, null, true);
    }

    private void switchChannelSource(boolean isAutoFailover, String customStatus, String toastMessage) {
        Channel ch = ChannelCatalog.CHANNELS.get(channelIndex);
        if (!ch.hasBackup()) {
            showStatusToast("当前频道暂无备用线路");
            return;
        }
        cancelZapPreview(false);
        boolean wasShowingError = loadingActionBarVisible;
        usingBackupSource = !usingBackupSource;
        if (isAutoFailover || wasShowingError) {
            backupAutoTried = true;
        } else {
            backupAutoTried = false;
        }
        String targetSrc = Channel.describeSource(ch.getActiveUrl(usingBackupSource));
        String status = customStatus != null ? customStatus : ("正在切换至" + targetSrc + "源...");
        commitLoadChannel(channelIndex, false, status, true);
        if (toastMessage != null && !toastMessage.isEmpty()) {
            showStatusToast(toastMessage);
        } else if (!isAutoFailover) {
            showStatusToast("已切换线路：" + targetSrc);
        }
    }

    private void switchToPreviousChannel() {
        cancelZapPreview(false);
        if (previousChannelIndex >= 0 && previousChannelIndex != channelIndex) {
            commitLoadChannel(previousChannelIndex, false, null);
        } else {
            showStatusToast("暂无上一观看频道");
        }
    }

    private void cancelScheduledRunnables() {
        handler.removeCallbacksAndMessages(null);
        loadingFallbackRunnable = null;
        netErrorRetryRunnable = null;
        pendingZapRunnable = null;
        exoBufferWatchdogRunnable = null;
        exoRecoveryRunnable = null;
        drawerOkLongPressRunnable = null;
        fullscreenOkLongPressRunnable = null;
        numberInputTimeoutRunnable = null;
        previewChannelIndex = -1;
        fullscreenOkDownSeen = false;
        fullscreenOkLongPressed = false;
    }

    private void cleanupWebViewBeforeSwitch() {
        if (webView == null) return;
        try {
            webView.evaluateJavascript(
                    "(function(){" +
                    "  if(window.__cctvAutoFsTimer){clearTimeout(window.__cctvAutoFsTimer);window.__cctvAutoFsTimer=null;}" +
                    "  if(window.__cctvFlTimer){clearTimeout(window.__cctvFlTimer);window.__cctvFlTimer=null;}" +
                    "  try{if(window.__cctvHlsInstance){window.__cctvHlsInstance.destroy();window.__cctvHlsInstance=null;}}catch(e){}" +
                    "  var vs=document.querySelectorAll('video');" +
                    "  for(var i=0;i<vs.length;i++){try{vs[i].pause();vs[i].muted=true;vs[i].removeAttribute('src');vs[i].load();}catch(e){}}" +
                    "  var cvs=document.querySelectorAll('#dhc-canvas canvas');" +
                    "  for(var j=0;j<cvs.length;j++){try{var gl=cvs[j].getContext('webgl')||cvs[j].getContext('experimental-webgl');if(gl){var ext=gl.getExtension('WEBGL_lose_context');if(ext)ext.loseContext();}}catch(e){}}" +
                    "})()",
                    null);
            webView.stopLoading();
            channelSwitchCount++;
            if (channelSwitchCount % 16 == 0) {
                webView.clearCache(false);
            }
            webView.setVisibility(View.VISIBLE);
            webView.setLayerType(View.LAYER_TYPE_HARDWARE, null);
            webView.requestLayout();
            webView.invalidate();
        } catch (Throwable ignored) {
        }
    }

    private void commitLoadChannel(int requestedIndex, boolean isManualRefresh, String customStatus) {
        commitLoadChannel(requestedIndex, isManualRefresh, customStatus, false);
    }

    private void commitLoadChannel(int requestedIndex, boolean isManualRefresh, String customStatus,
                                   boolean keepSourceSelection) {
        cancelScheduledRunnables();
        cancelPendingChecks();

        // 彻底取消并隐藏所有浮层动画，杜绝旧动画 withEndAction 竞态
        progressHint.animate().cancel();
        progressHint.setVisibility(View.GONE);
        progressHint.setAlpha(1f);
        channelHintBox.animate().cancel();
        channelHintBox.setVisibility(View.GONE);
        channelHintBox.setAlpha(1f);
        if (channelListVisible) hideChannelList();
        if (controlBarVisible) hideQuickControlBar();
        clearNumberInput();

        int nextIndex = normalizeChannelIndex(requestedIndex);
        if (lastCommittedChannelIndex >= 0 && nextIndex != lastCommittedChannelIndex) {
            previousChannelIndex = lastCommittedChannelIndex;
        }
        boolean isSameChannel = (nextIndex == lastCommittedChannelIndex);
        channelIndex = nextIndex;
        lastCommittedChannelIndex = nextIndex;
        lastKnownQualityLabel = "高清直播";

        Channel channel = ChannelCatalog.CHANNELS.get(channelIndex);
        if (!keepSourceSelection || !isSameChannel || !channel.hasBackup()) {
            usingBackupSource = false;
            backupAutoTried = false;
        }
        String activeUrl = channel.getActiveUrl(usingBackupSource);

        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .edit()
                .putInt(KEY_LAST_CHANNEL_INDEX, channelIndex)
                .putString(KEY_LAST_CHANNEL_URL, channel.officialUrl)
                .apply();

        loadGeneration++;
        committedGeneration = 0;
        mainFrameErrorGen = 0;
        capturedM3u8Url = null;
        hlsPlayerInjected = false;
        autoReloadCount = 0;
        exoRecoveryCount = 0;
        redirectRetryCount = 0;
        exitCustomFullscreen();

        expectedOfficialUrl = activeUrl;
        final boolean useDesktop = needsDesktopUA(activeUrl);
        currentUseExoOnM3u8 = needsExoPlayerOnM3u8(activeUrl);
        releaseExoPlayer();

        String srcName = channel.hasBackup() ? Channel.describeSource(activeUrl) : "官方";
        String statusMsg = customStatus != null
                ? customStatus
                : (isManualRefresh ? ("正在刷新" + srcName + "直播信号...") : ("正在连接" + srcName + "直播信号..."));
        showLoadingOverlay(channel, getDisplayNumberForIndex(channelIndex), statusMsg);
        scheduleLoadingOverlayFallback(loadGeneration);

        cleanupWebViewBeforeSwitch();

        Log.i(TAG, "loadChannel[" + channelIndex + "] " + channel.name
                + (channel.hasBackup() ? (" [" + srcName + (usingBackupSource ? "/备" : "/主") + "]") : "")
                + " | UA=" + (useDesktop ? "DESKTOP" : "MOBILE") + " | url=" + activeUrl);
        webView.getSettings().setUserAgentString(useDesktop ? DESKTOP_UA : null);
        if (useDesktop) {
            loadDesktopPageWithHeaders(activeUrl);
        } else {
            webView.loadUrl(activeUrl);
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
            return lc.equals("m.yangshipin.cn") || lc.endsWith(".m.yangshipin.cn")
                    || lc.equals("ydh5.yangshipin.cn") || lc.endsWith(".ydh5.yangshipin.cn");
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
        channelHintBox.animate().alpha(1f).setDuration(180L).start();
        handler.postDelayed(hideChannelHint, CHANNEL_HINT_DURATION_MS);
    }

    // ==================== 白屏/异常诊断与自动重试 ====================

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

        Channel ch = ChannelCatalog.CHANNELS.get(channelIndex);
        showLoadingOverlay(ch, getDisplayNumberForIndex(channelIndex), statusMessage);
        currentLoadingProgress = 24;
        loadingProgressBar.setProgress(currentLoadingProgress);

        cleanupWebViewBeforeSwitch();
        if (autoReloadCount >= 2) {
            try { webView.clearCache(false); } catch (Throwable ignored) {}
        }
        if (needsDesktopUA(target)) {
            loadDesktopPageWithHeaders(target);
        } else {
            webView.loadUrl(target);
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

        final boolean checkGreen = loadingOverlayVisible;
        String js =
                "(function(){" +
                "  var v=document.querySelector('video[id^=myvideo]')" +
                "     || document.querySelector('.video-js video')" +
                "     || document.querySelector('video.video-js')" +
                "     || document.getElementById('h5player_player')" +
                "     || document.getElementById('cctv-hls-player')" +
                "     || document.querySelector('video');" +
                "  var m3u8=window.__cctvM3u8Url||'';" +
                "  if(v){" +
                "    var r=v.getBoundingClientRect();" +
                "    var cs=window.getComputedStyle(v);" +
                "    var diag='x='+Math.round(r.left)+' y='+Math.round(r.top)+' w='+Math.round(r.width)+' h='+Math.round(r.height)+" +
                "             ' display='+cs.display+' visibility='+cs.visibility+' opacity='+cs.opacity+" +
                "             ' zIndex='+cs.zIndex+' objectFit='+cs.objectFit+' muted='+v.muted+' paused='+v.paused+" +
                "             ' vw='+v.videoWidth+' vh='+v.videoHeight+' id='+(v.id||'');" +
                "    var st=v.paused?'PAUSED':((v.videoWidth===0||v.videoHeight===0)?'BLACK_SCREEN':'PLAYING');" +
                (checkGreen
                        ? "    if(st==='PLAYING'&&window.__cctvCheckFrameHealth&&window.__cctvCheckFrameHealth(v)==='GREEN')st='GREEN_SCREEN';"
                        : "") +
                "    return 'OK:'+st+' src='+(v.src||v.currentSrc||'none').substring(0,60)+'|M3U8='+m3u8+'|'+diag;" +
                "  }" +
                "  var dhc=document.querySelector('#dhc-canvas canvas');" +
                "  if(dhc&&dhc.width>0&&dhc.height>0){" +
                "    var cr=dhc.getBoundingClientRect();" +
                "    return 'OK:PLAYING src=dhc-webgl-canvas|M3U8='+m3u8+'|w='+Math.round(cr.width)+' h='+Math.round(cr.height)+' cw='+dhc.width+' ch='+dhc.height;" +
                "  }" +
                "  var txt=(document.body&&document.body.innerText||'').replace(/\\s+/g,' ').trim();" +
                "  var info=['M3U8='+m3u8,'已等='+" + (elapsedMs / 1000) + ",'URL='+location.href,'TITLE='+document.title," +
                "            'RS='+document.readyState,'videos='+document.getElementsByTagName('video').length," +
                "            'BODY='+txt.substring(0,120)];" +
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
                    injectHlsPlayer(capturedM3u8Url, gen);
                } else if (elapsedMs >= 10000L && !canFallbackHls && autoReloadCount < MAX_AUTO_RELOAD) {
                    triggerChannelAutoRetry(gen, "未检测到视频画面，正在自动重试...");
                }
            } else if (state.contains("GREEN_SCREEN") && loadingOverlayVisible) {
                Log.w(TAG, "=== 绿屏诊断(" + elapsedMs + "ms) ===\n" + state);
                if (autoReloadCount < MAX_AUTO_RELOAD) {
                    triggerChannelAutoRetry(gen, "正在优化视频解码...");
                }
            } else if (state.contains("BLACK_SCREEN")) {
                Log.w(TAG, "=== 有声音无画面(" + elapsedMs + "ms) ===\n" + state);
                if (elapsedMs >= 10000L && canFallbackHls) {
                    hlsPlayerInjected = true;
                    injectHlsPlayer(capturedM3u8Url, gen);
                } else if (elapsedMs >= 10000L && autoReloadCount < MAX_AUTO_RELOAD) {
                    triggerChannelAutoRetry(gen, "画面缓冲超时，正在切换线路重连...");
                }
            } else if (state.contains("PAUSED")) {
                Log.i(TAG, "=== 视频暂停重试(" + elapsedMs + "ms) === " + state);
                if (elapsedMs >= 10000L && canFallbackHls) {
                    hlsPlayerInjected = true;
                    injectHlsPlayer(capturedM3u8Url, gen);
                } else if (elapsedMs >= 10000L && autoReloadCount < MAX_AUTO_RELOAD
                        && (loadingOverlayVisible || state.contains("src=none") || state.contains("vw=0"))) {
                    triggerChannelAutoRetry(gen, "播放启动超时，正在自动重连...");
                } else {
                    webView.evaluateJavascript(
                            "(function(){" +
                            "  var v=document.querySelector('video[id^=myvideo]')||document.querySelector('.video-js video')||document.getElementById('h5player_player')||document.querySelector('video');" +
                            "  if(!v||!(v.currentSrc||v.src))return;" +
                            "  var pp=null;if(window.videojs&&v.id){try{pp=window.videojs.getPlayer(v.id);}catch(e){}}" +
                            "  try{v.muted=false;v.volume=1;}catch(e){}" +
                            "  var p2=pp?pp.play():v.play();" +
                            "  if(p2&&p2.catch){p2.catch(function(){try{v.muted=true;var pm=pp?pp.play():v.play();if(pm&&pm.then){pm.then(function(){setTimeout(function(){try{v.muted=false;v.volume=1;}catch(e){}if(pp){try{pp.muted(false);}catch(e2){}}},350);}).catch(function(){});}}catch(e){}});}" +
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

    // ==================== 触摸与遥控器统一交互引擎 ====================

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
        if (loadingActionBarVisible && isTouchInsideView(loadingActionBar, ev)) {
            return super.dispatchTouchEvent(ev);
        }
        if (controlBarVisible && isTouchInsideView(quickControlContainer, ev)) {
            resetControlBarAutoHide();
            return super.dispatchTouchEvent(ev);
        }
        if (gestureDetector.onTouchEvent(ev)) {
            return true;
        }
        return super.dispatchTouchEvent(ev);
    }

    private static int mapDigitKeyCode(int code) {
        if (code >= KeyEvent.KEYCODE_0 && code <= KeyEvent.KEYCODE_9) {
            return code - KeyEvent.KEYCODE_0;
        }
        if (code >= KeyEvent.KEYCODE_NUMPAD_0 && code <= KeyEvent.KEYCODE_NUMPAD_9) {
            return code - KeyEvent.KEYCODE_NUMPAD_0;
        }
        return -1;
    }

    private static boolean isConfirmKey(int code) {
        return code == KeyEvent.KEYCODE_DPAD_CENTER
                || code == KeyEvent.KEYCODE_ENTER
                || code == KeyEvent.KEYCODE_NUMPAD_ENTER;
    }

    private static boolean isHandledRemoteKey(int code) {
        return mapDigitKeyCode(code) >= 0
                || isConfirmKey(code)
                || code == KeyEvent.KEYCODE_BACK
                || code == KeyEvent.KEYCODE_DEL
                || code == KeyEvent.KEYCODE_DPAD_LEFT
                || code == KeyEvent.KEYCODE_DPAD_RIGHT
                || code == KeyEvent.KEYCODE_DPAD_UP
                || code == KeyEvent.KEYCODE_DPAD_DOWN
                || code == KeyEvent.KEYCODE_CHANNEL_UP
                || code == KeyEvent.KEYCODE_CHANNEL_DOWN
                || code == KeyEvent.KEYCODE_PAGE_UP
                || code == KeyEvent.KEYCODE_PAGE_DOWN
                || code == KeyEvent.KEYCODE_MENU
                || code == KeyEvent.KEYCODE_INFO
                || code == KeyEvent.KEYCODE_BOOKMARK
                || code == KeyEvent.KEYCODE_STAR
                || code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                || code == KeyEvent.KEYCODE_F5
                || code == KeyEvent.KEYCODE_REFRESH;
    }

    private void cancelDrawerOkLongPress() {
        if (drawerOkLongPressRunnable != null) {
            handler.removeCallbacks(drawerOkLongPressRunnable);
            drawerOkLongPressRunnable = null;
        }
    }

    private void cancelFullscreenOkLongPress() {
        if (fullscreenOkLongPressRunnable != null) {
            handler.removeCallbacks(fullscreenOkLongPressRunnable);
            fullscreenOkLongPressRunnable = null;
        }
    }

    private void moveDrawerSelection(int delta, boolean immediateScroll) {
        cancelDrawerOkLongPress();
        drawerOkDownSeen = false;
        drawerOkLongPressed = false;
        int n = visibleDrawerIndices.size();
        if (n <= 0) return;
        selectedListIndex = ((selectedListIndex + delta) % n + n) % n;
        updateListHighlight(!immediateScroll);
        resetDrawerAutoHide();
    }

    private void handlePlayPauseToggle() {
        if (exoPlayerActive && exoPlayer != null) {
            if (exoPlayer.isPlaying()) {
                exoPlayer.pause();
                showStatusToast("已暂停播放");
            } else {
                exoPlayer.seekToDefaultPosition();
                exoPlayer.play();
                showStatusToast("已恢复直播");
            }
        } else if (webView != null && !isDestroyed) {
            webView.evaluateJavascript(
                    "(function(){var v=document.querySelector('video');if(!v)return;if(v.paused){v.play().catch(function(){});}else{v.pause();}})()",
                    null);
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        if (!isHandledRemoteKey(code)) {
            return super.dispatchKeyEvent(event);
        }

        int action = event.getAction();
        // 统一消费 ACTION_UP，避免松手按键透传给底层 WebView 或系统触发二次行为
        if (action == KeyEvent.ACTION_UP) {
            if (isConfirmKey(code)) {
                if (channelListVisible && drawerOkDownSeen) {
                    cancelDrawerOkLongPress();
                    boolean shouldSelect = !drawerOkLongPressed;
                    drawerOkDownSeen = false;
                    drawerOkLongPressed = false;
                    if (shouldSelect) {
                        selectChannelFromList();
                    }
                } else if (fullscreenOkDownSeen) {
                    cancelFullscreenOkLongPress();
                    boolean shouldOpenDrawer = !fullscreenOkLongPressed
                            && !channelListVisible && !controlBarVisible && !loadingActionBarVisible;
                    fullscreenOkDownSeen = false;
                    fullscreenOkLongPressed = false;
                    if (shouldOpenDrawer) {
                        showChannelList();
                    }
                }
            }
            return true;
        }
        if (action != KeyEvent.ACTION_DOWN) {
            return true;
        }

        int repeat = event.getRepeatCount();
        if (!isConfirmKey(code)) {
            cancelFullscreenOkLongPress();
            fullscreenOkDownSeen = false;
            fullscreenOkLongPressed = false;
        }

        // 1. 数字键 0-9（含 NUMPAD）及退格修正：智能数字直跳
        int digit = mapDigitKeyCode(code);
        if (digit >= 0) {
            if (repeat == 0) {
                cancelZapPreview(false);
                if (channelListVisible) hideChannelList();
                if (controlBarVisible) hideQuickControlBar();
                handleNumberInput(digit);
            }
            return true;
        }
        if (code == KeyEvent.KEYCODE_DEL) {
            if (repeat == 0 && pendingNumber.length() > 0) {
                handleNumberBackspace();
            }
            return true;
        }

        // 2. OK / Enter 键
        if (isConfirmKey(code)) {
            if (pendingNumber.length() > 0) {
                if (repeat == 0) confirmPendingNumberImmediately();
                return true;
            }
            if (previewChannelIndex >= 0) {
                if (repeat == 0) confirmZapPreviewImmediately();
                return true;
            }
            if (channelListVisible) {
                if (repeat == 0) {
                    drawerOkDownSeen = true;
                    drawerOkLongPressed = false;
                    cancelDrawerOkLongPress();
                    drawerOkLongPressRunnable = () -> {
                        drawerOkLongPressRunnable = null;
                        if (channelListVisible && selectedListIndex >= 0
                                && selectedListIndex < visibleDrawerIndices.size()) {
                            drawerOkLongPressed = true;
                            toggleFavoriteForIndex(visibleDrawerIndices.get(selectedListIndex));
                            resetDrawerAutoHide();
                        }
                    };
                    handler.postDelayed(drawerOkLongPressRunnable, 480L);
                } else if ((repeat == 1 || event.isLongPress()) && drawerOkDownSeen && !drawerOkLongPressed) {
                    cancelDrawerOkLongPress();
                    if (selectedListIndex >= 0 && selectedListIndex < visibleDrawerIndices.size()) {
                        drawerOkLongPressed = true;
                        toggleFavoriteForIndex(visibleDrawerIndices.get(selectedListIndex));
                        resetDrawerAutoHide();
                    }
                }
                return true;
            }
            if (controlBarVisible) {
                if (repeat == 0 && selectedControlIndex >= 0 && selectedControlIndex < controlButtons.length) {
                    controlButtons[selectedControlIndex].performClick();
                }
                return true;
            }
            if (loadingActionBarVisible) {
                if (repeat == 0 && selectedLoadingActionIndex >= 0
                        && selectedLoadingActionIndex < loadingActionButtons.length) {
                    loadingActionButtons[selectedLoadingActionIndex].performClick();
                }
                return true;
            }
            // 全屏观看态：短按 OK 打开频道列表，长按 OK (480ms 或系统 FLAG_LONG_PRESS/repeat) 呼出底部快捷控制栏
            if (repeat == 0) {
                fullscreenOkDownSeen = true;
                fullscreenOkLongPressed = false;
                cancelFullscreenOkLongPress();
                fullscreenOkLongPressRunnable = () -> {
                    fullscreenOkLongPressRunnable = null;
                    if (!channelListVisible && !controlBarVisible && !loadingActionBarVisible) {
                        fullscreenOkLongPressed = true;
                        showQuickControlBar(true);
                    }
                };
                handler.postDelayed(fullscreenOkLongPressRunnable, 480L);
            } else if ((repeat == 1 || event.isLongPress()) && fullscreenOkDownSeen && !fullscreenOkLongPressed) {
                cancelFullscreenOkLongPress();
                fullscreenOkLongPressed = true;
                showQuickControlBar(true);
            }
            return true;
        }

        // 3. 返回键：依次取消换台预览 -> 收起控制栏 -> 抽屉 -> 取消数字输入 -> 退出网页全屏 -> 双击防误退
        if (code == KeyEvent.KEYCODE_BACK) {
            if (repeat > 0) return true;
            if (previewChannelIndex >= 0) {
                cancelZapPreview(true);
                return true;
            }
            if (controlBarVisible) {
                hideQuickControlBar();
                return true;
            }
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

        // 4. 左键
        if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
            if (channelListVisible) {
                if (repeat == 0) {
                    switchDrawerCategory(-1);
                    resetDrawerAutoHide();
                }
            } else if (controlBarVisible) {
                moveControlBarSelection(-1);
            } else if (loadingActionBarVisible) {
                moveLoadingActionSelection(-1);
            } else if (repeat == 0) {
                switchToPreviousChannel();
            }
            return true;
        }

        // 5. 右键：抽屉中切下分类；观看时呼出快捷控制栏（默认高亮「刷新」，防误触刷黑且兼容无菜单键极简遥控器）
        if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
            if (channelListVisible) {
                if (repeat == 0) {
                    switchDrawerCategory(1);
                    resetDrawerAutoHide();
                }
            } else if (controlBarVisible) {
                moveControlBarSelection(1);
            } else if (loadingActionBarVisible) {
                moveLoadingActionSelection(1);
            } else if (repeat == 0) {
                cancelZapPreview(false);
                showQuickControlBar(true);
            }
            return true;
        }

        // 6. 上键 / 频道- / PageUp
        if (code == KeyEvent.KEYCODE_DPAD_UP
                || code == KeyEvent.KEYCODE_CHANNEL_DOWN
                || code == KeyEvent.KEYCODE_PAGE_UP) {
            if (pendingNumber.length() > 0) clearNumberInput();
            if (channelListVisible) {
                int step = (code == KeyEvent.KEYCODE_DPAD_UP) ? -1 : -DRAWER_PAGE_STEP;
                moveDrawerSelection(step, repeat > 0 || Math.abs(step) > 1);
            } else {
                if (controlBarVisible) hideQuickControlBar();
                int delta = (code == KeyEvent.KEYCODE_DPAD_UP && reverseUpDown) ? 1 : -1;
                switchRelativeChannelDebounced(delta);
            }
            return true;
        }

        // 7. 下键 / 频道+ / PageDown
        if (code == KeyEvent.KEYCODE_DPAD_DOWN
                || code == KeyEvent.KEYCODE_CHANNEL_UP
                || code == KeyEvent.KEYCODE_PAGE_DOWN) {
            if (pendingNumber.length() > 0) clearNumberInput();
            if (channelListVisible) {
                int step = (code == KeyEvent.KEYCODE_DPAD_DOWN) ? 1 : DRAWER_PAGE_STEP;
                moveDrawerSelection(step, repeat > 0 || Math.abs(step) > 1);
            } else {
                if (controlBarVisible) hideQuickControlBar();
                int delta = (code == KeyEvent.KEYCODE_DPAD_DOWN && reverseUpDown) ? -1 : 1;
                switchRelativeChannelDebounced(delta);
            }
            return true;
        }

        // 8. 菜单键：抽屉中收藏当前高亮台；报错栏中打开抽屉另选台；观看时呼出/收起快捷控制栏
        if (code == KeyEvent.KEYCODE_MENU) {
            if (repeat > 0) return true;
            if (channelListVisible) {
                if (selectedListIndex >= 0 && selectedListIndex < visibleDrawerIndices.size()) {
                    toggleFavoriteForIndex(visibleDrawerIndices.get(selectedListIndex));
                    resetDrawerAutoHide();
                }
            } else if (loadingActionBarVisible) {
                showChannelList();
            } else if (controlBarVisible) {
                hideQuickControlBar();
            } else {
                cancelZapPreview(false);
                showQuickControlBar(true);
            }
            return true;
        }

        // 9. 信息键 / 收藏键 / 刷新键 / 播放暂停键
        if (code == KeyEvent.KEYCODE_INFO) {
            if (repeat == 0 && !loadingOverlayVisible) {
                Channel ch = ChannelCatalog.CHANNELS.get(channelIndex);
                showChannelHint(ch.name, getDisplayNumberForIndex(channelIndex),
                        buildChannelSubtitle(lastKnownQualityLabel, true));
            }
            return true;
        }
        if (code == KeyEvent.KEYCODE_BOOKMARK || code == KeyEvent.KEYCODE_STAR) {
            if (repeat == 0) {
                int targetIdx = (channelListVisible && selectedListIndex >= 0
                        && selectedListIndex < visibleDrawerIndices.size())
                        ? visibleDrawerIndices.get(selectedListIndex) : channelIndex;
                toggleFavoriteForIndex(targetIdx);
                if (controlBarVisible) refreshQuickControlLabels();
            }
            return true;
        }
        if (code == KeyEvent.KEYCODE_F5 || code == KeyEvent.KEYCODE_REFRESH) {
            if (repeat == 0) reloadCurrentChannel();
            return true;
        }
        if (code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
            if (repeat == 0) handlePlayPauseToggle();
            return true;
        }

        return true;
    }

    // ==================== 生命周期 ====================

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
        if (exoBufferWatchdogRunnable != null) {
            handler.removeCallbacks(exoBufferWatchdogRunnable);
            exoBufferWatchdogRunnable = null;
        }
        if (exoRecoveryRunnable != null) {
            handler.removeCallbacks(exoRecoveryRunnable);
            exoRecoveryRunnable = null;
        }
        if (exoPlayerActive && exoPlayer != null) {
            exoPausedAtMs = SystemClock.uptimeMillis();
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
                    long bgElapsed = exoPausedAtMs > 0 ? (SystemClock.uptimeMillis() - exoPausedAtMs) : 0;
                    if (bgElapsed >= EXO_BACKGROUND_RESYNC_MS) {
                        exoPlayer.seekToDefaultPosition();
                    }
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

    // ==================== ExoPlayer 原生播放与全生命周期自愈 ====================

    /**
     * 使用 TextureView Matrix 精确渲染三种画幅模式，无任何布局闪烁与父容器裁切限制。
     */
    private void updateExoPlayerViewTransform() {
        if (exoPlayerView == null || rootContainer == null) return;
        int cw = rootContainer.getWidth();
        int ch = rootContainer.getHeight();
        if (cw <= 0 || ch <= 0) return;

        Matrix matrix = new Matrix();
        if (exoVideoWidth > 0 && exoVideoHeight > 0 && aspectMode != ASPECT_STRETCH) {
            float videoRatio = (exoVideoWidth * exoPixelWidthHeightRatio) / exoVideoHeight;
            float viewRatio = (float) cw / ch;
            float scaleX = 1f;
            float scaleY = 1f;
            if (aspectMode == ASPECT_FIT) {
                if (videoRatio > viewRatio) {
                    scaleY = viewRatio / videoRatio;
                } else {
                    scaleX = videoRatio / viewRatio;
                }
            } else if (aspectMode == ASPECT_CROP) {
                if (videoRatio > viewRatio) {
                    scaleX = videoRatio / viewRatio;
                } else {
                    scaleY = viewRatio / videoRatio;
                }
            }
            matrix.setScale(scaleX, scaleY, cw / 2f, ch / 2f);
        }
        exoPlayerView.setTransform(matrix);
    }

    private void cancelExoBufferWatchdog() {
        if (exoBufferWatchdogRunnable != null) {
            handler.removeCallbacks(exoBufferWatchdogRunnable);
            exoBufferWatchdogRunnable = null;
        }
    }

    private void triggerExoStreamRecovery(final int gen, final String reason) {
        if (isDestroyed || pausedByLifecycle || gen != loadGeneration || expectedOfficialUrl == null) return;
        cancelExoBufferWatchdog();

        if (exoRecoveryCount < MAX_EXO_RECOVERY) {
            exoRecoveryCount++;
            final int attempt = exoRecoveryCount;
            final long delayMs = attempt == 1 ? 1000L : (attempt == 2 ? 2500L : 4500L);
            Log.w(TAG, "[EXO_SELF_HEAL #" + attempt + "/" + MAX_EXO_RECOVERY + "] gen=" + gen + " reason=" + reason);

            releaseExoPlayer();
            Channel ch = ChannelCatalog.CHANNELS.get(channelIndex);
            showLoadingOverlay(ch, getDisplayNumberForIndex(channelIndex),
                    reason + "，正在自动重连 (" + attempt + "/" + MAX_EXO_RECOVERY + ")...");
            currentLoadingProgress = 30;
            loadingProgressBar.setProgress(currentLoadingProgress);

            if (exoRecoveryRunnable != null) {
                handler.removeCallbacks(exoRecoveryRunnable);
            }
            exoRecoveryRunnable = () -> {
                exoRecoveryRunnable = null;
                if (isDestroyed || pausedByLifecycle || gen != loadGeneration || expectedOfficialUrl == null) return;
                committedGeneration = 0;
                mainFrameErrorGen = 0;
                capturedM3u8Url = null;
                hlsPlayerInjected = false;
                redirectRetryCount = 0;
                currentUseExoOnM3u8 = needsExoPlayerOnM3u8(expectedOfficialUrl);
                cleanupWebViewBeforeSwitch();
                if (needsDesktopUA(expectedOfficialUrl)) {
                    loadDesktopPageWithHeaders(expectedOfficialUrl);
                } else {
                    webView.loadUrl(expectedOfficialUrl);
                }
                scheduleWhiteScreenCheck();
                scheduleLoadingOverlayFallback(gen);
            };
            handler.postDelayed(exoRecoveryRunnable, delayMs);
            return;
        }

        // 达到最大自动恢复次数，若有备用源则先自动切源，否则给出恢复菜单
        Channel ch = ChannelCatalog.CHANNELS.get(channelIndex);
        if (ch.hasBackup() && !backupAutoTried) {
            backupAutoTried = true;
            String oldSrc = Channel.describeSource(ch.getActiveUrl(usingBackupSource));
            String newSrc = Channel.describeSource(ch.getActiveUrl(!usingBackupSource));
            Log.w(TAG, "[EXO_FAILOVER] " + ch.name + " " + oldSrc + " 断流(" + reason + ") -> 自动切换 " + newSrc);
            switchChannelSource(true,
                    oldSrc + "信号中断，正在切换" + newSrc + "源...",
                    oldSrc + "信号中断，已自动切换" + newSrc);
            return;
        }

        releaseExoPlayer();
        showLoadingOverlay(ch, getDisplayNumberForIndex(channelIndex),
                reason + "，自动重连失败，请选择重试或切换频道");
        loadingSpinner.setVisibility(View.GONE);
        showLoadingActionBar();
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
                    .setConnectTimeoutMs(10000)
                    .setReadTimeoutMs(12000)
                    .setAllowCrossProtocolRedirects(true)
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
                    if (isDestroyed || gen != loadGeneration || !exoPlayerActive) return;

                    if (state == Player.STATE_READY) {
                        cancelExoBufferWatchdog();
                    } else if (state == Player.STATE_BUFFERING && !pausedByLifecycle) {
                        cancelExoBufferWatchdog();
                        exoBufferWatchdogRunnable = () -> {
                            exoBufferWatchdogRunnable = null;
                            if (!isDestroyed && !pausedByLifecycle && gen == loadGeneration && exoPlayerActive
                                    && exoPlayer != null && exoPlayer.getPlaybackState() == Player.STATE_BUFFERING) {
                                triggerExoStreamRecovery(gen, "信号缓冲超时");
                            }
                        };
                        handler.postDelayed(exoBufferWatchdogRunnable, EXO_BUFFER_WATCHDOG_MS);
                    } else if (state == Player.STATE_ENDED && !pausedByLifecycle) {
                        triggerExoStreamRecovery(gen, "直播流已中断");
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
                    updateExoPlayerViewTransform();
                }

                @Override
                public void onRenderedFirstFrame() {
                    Log.i(TAG, "[EXOPLAYER_FIRST_FRAME]");
                    exoRecoveryCount = 0;
                    cancelExoBufferWatchdog();
                    updateExoPlayerViewTransform();
                    dismissLoadingOverlay(gen, formatQualityLabel(exoVideoWidth, exoVideoHeight, true));
                }

                @Override
                public void onPlayerError(PlaybackException error) {
                    Log.e(TAG, "[EXOPLAYER_ERR] code=" + error.errorCode + " " + error.getMessage(), error);
                    if (!isDestroyed && !pausedByLifecycle && gen == loadGeneration) {
                        triggerExoStreamRecovery(gen, "信号波动 (" + error.errorCode + ")");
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

            rootContainer.addView(textureView, Math.min(1, rootContainer.getChildCount()));
            exoPlayerView = textureView;
            updateExoPlayerViewTransform();

            MediaSource ms = hlsFactory.createMediaSource(MediaItem.fromUri(m3u8Url));
            exoPlayer.setMediaSource(ms);
            exoPlayer.prepare();
            exoPlayer.setPlayWhenReady(true);
        } catch (Throwable t) {
            Log.e(TAG, "[EXOPLAYER_ERR] 创建 ExoPlayer 失败: " + t.getMessage(), t);
            // 关键修复：回退网页播放前必须关闭 currentUseExoOnM3u8，彻底避免死循环
            currentUseExoOnM3u8 = false;
            releaseExoPlayer();
            if (expectedOfficialUrl != null && !isDestroyed) {
                loadDesktopPageWithHeaders(expectedOfficialUrl);
            }
            showStatusToast("原生播放器初始化失败，已切回网页播放");
        }
    }

    private void releaseExoPlayer() {
        try {
            cancelExoBufferWatchdog();
            if (exoRecoveryRunnable != null) {
                handler.removeCallbacks(exoRecoveryRunnable);
                exoRecoveryRunnable = null;
            }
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
            try { cb.onCustomViewHidden(); } catch (Throwable ignored) {}
        }
        if (rootContainer != null) {
            try { rootContainer.removeView(viewToRemove); } catch (Throwable ignored) {}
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
        cancelScheduledRunnables();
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

    // ==================== 频道列表抽屉（收藏夹 + 分省分组 + O(1) 高亮） ====================

    private static int extractChannelNumber(String name) {
        if (name == null) return 999;
        int idx = name.indexOf("CCTV-");
        if (idx < 0) return 999;
        int start = idx + 5;
        int end = start;
        while (end < name.length() && Character.isDigit(name.charAt(end))) end++;
        if (end == start) return 999;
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
        cancelDrawerOkLongPress();
        drawerOkDownSeen = false;
        drawerOkLongPressed = false;
        int n = DRAWER_CATEGORIES.length;
        selectedCategoryIndex = ((selectedCategoryIndex + delta) % n + n) % n;
        renderCategoryTabs();
        rebuildDrawerListItems(true);
        updateListHighlight(false);
    }

    private void renderCategoryTabs() {
        if (channelCategoryTabs == null) return;
        channelCategoryTabs.removeAllViews();
        int padH = dpToPx(5);
        int padV = dpToPx(useLargeTvUi ? 7 : 5);
        int gap = dpToPx(4);

        // 左侧 ◀ 方向引导标（点击或遥控器左键切上一分类）
        TextView leftArrow = new TextView(this);
        leftArrow.setText("◀");
        leftArrow.setTextSize(10);
        leftArrow.setTextColor(Color.parseColor("#80FBBF24"));
        leftArrow.setGravity(Gravity.CENTER);
        leftArrow.setPadding(dpToPx(2), padV, dpToPx(5), padV);
        leftArrow.setClickable(true);
        leftArrow.setOnClickListener(v -> {
            switchDrawerCategory(-1);
            resetDrawerAutoHide();
        });
        channelCategoryTabs.addView(leftArrow);

        for (int i = 0; i < DRAWER_CATEGORIES.length; i++) {
            final int catIdx = i;
            boolean active = (i == selectedCategoryIndex);
            TextView tab = new TextView(this);
            tab.setText(DRAWER_CATEGORIES[i]);
            tab.setTextSize(useLargeTvUi ? 13 : 12);
            tab.setSingleLine(true);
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
                rebuildDrawerListItems(true);
                updateListHighlight(false);
                resetDrawerAutoHide();
            });
            channelCategoryTabs.addView(tab);
        }

        // 右侧 ▶ 方向引导标（点击或遥控器右键切下一分类）
        TextView rightArrow = new TextView(this);
        rightArrow.setText("▶");
        rightArrow.setTextSize(10);
        rightArrow.setTextColor(Color.parseColor("#80FBBF24"));
        rightArrow.setGravity(Gravity.CENTER);
        rightArrow.setPadding(dpToPx(5), padV, dpToPx(2), padV);
        rightArrow.setClickable(true);
        rightArrow.setOnClickListener(v -> {
            switchDrawerCategory(1);
            resetDrawerAutoHide();
        });
        channelCategoryTabs.addView(rightArrow);
    }

    private void addDrawerGroupHeader(String groupName) {
        TextView header = new TextView(this);
        header.setText(groupName);
        header.setTextSize(11);
        header.setTextColor(Color.parseColor("#99FBBF24"));
        header.setTypeface(null, Typeface.BOLD);
        header.setPadding(dpToPx(12), dpToPx(10), dpToPx(12), dpToPx(4));
        channelListItems.addView(header);
    }

    private void rebuildDrawerListItems(boolean locatePlayingChannel) {
        if (sortedChannelIndices == null) buildSortedChannelList();
        channelListItems.removeAllViews();
        visibleDrawerIndices.clear();
        visibleDrawerRows.clear();
        lastHighlightedListIndex = -1;
        if (locatePlayingChannel) {
            selectedListIndex = 0;
        }

        String activeCat = DRAWER_CATEGORIES[selectedCategoryIndex];
        boolean showFav = CAT_FAVORITES.equals(activeCat);
        boolean showAll = CAT_ALL.equals(activeCat);
        boolean showLocalGroups = Channel.CAT_LOCAL.equals(activeCat);

        int padH = dpToPx(12);
        int padV = dpToPx(useLargeTvUi ? 12 : 10);
        int rowGap = dpToPx(3);
        float numSp = useLargeTvUi ? 14f : 13f;
        float nameSp = useLargeTvUi ? 16.5f : 14.5f;
        String lastGroup = "";

        for (int i = 0; i < sortedChannelIndices.size(); i++) {
            final int origIdx = sortedChannelIndices.get(i);
            Channel ch = ChannelCatalog.CHANNELS.get(origIdx);
            boolean isFav = isFavoriteChannel(origIdx);
            if (showFav) {
                if (!isFav) continue;
            } else if (!showAll && !activeCat.equals(ch.category)) {
                continue;
            }

            if (showLocalGroups && !ch.group.isEmpty() && !ch.group.equals(lastGroup)) {
                lastGroup = ch.group;
                addDrawerGroupHeader(ch.group);
            }

            final int listPos = visibleDrawerIndices.size();
            visibleDrawerIndices.add(origIdx);
            boolean isPlaying = (origIdx == channelIndex);

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(padH, padV, dpToPx(6), padV);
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
            numTv.setTextSize(numSp);
            numTv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            numTv.setMinWidth(dpToPx(useLargeTvUi ? 32 : 28));

            TextView nameTv = new TextView(this);
            nameTv.setText(ch.name);
            nameTv.setTextSize(nameSp);
            nameTv.setSingleLine(true);
            nameTv.setEllipsize(TextUtils.TruncateAt.MARQUEE);
            nameTv.setMarqueeRepeatLimit(-1);
            LinearLayout.LayoutParams nameLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            nameLp.leftMargin = dpToPx(6);
            nameTv.setLayoutParams(nameLp);

            TextView liveTv = new TextView(this);
            liveTv.setText(isPlaying ? "●" : "");
            liveTv.setTextSize(11);
            liveTv.setPadding(dpToPx(4), 0, dpToPx(4), 0);
            liveTv.setVisibility(isPlaying ? View.VISIBLE : View.GONE);

            TextView favTv = new TextView(this);
            favTv.setText(isFav ? "★" : "☆");
            favTv.setTextSize(15);
            favTv.setGravity(Gravity.CENTER);
            favTv.setPadding(dpToPx(8), dpToPx(2), dpToPx(8), dpToPx(2));
            favTv.setClickable(true);
            favTv.setOnClickListener(v -> {
                toggleFavoriteForIndex(origIdx);
                resetDrawerAutoHide();
            });

            row.addView(numTv);
            row.addView(nameTv);
            row.addView(liveTv);
            row.addView(favTv);

            styleDrawerRow(row, false, isFav);
            if (isPlaying && locatePlayingChannel) {
                selectedListIndex = listPos;
            }
            visibleDrawerRows.add(row);
            channelListItems.addView(row);
        }

        if (visibleDrawerIndices.isEmpty()) {
            TextView emptyTv = new TextView(this);
            emptyTv.setText(showFav
                    ? (isTvDevice
                    ? "暂无收藏频道\n\n在频道列表选中任意台\n按「菜单键」或长按「OK」即可收藏"
                    : "暂无收藏频道\n\n点击任意频道右侧的 ☆\n即可加入常用收藏列表")
                    : "该分类暂无频道");
            emptyTv.setTextSize(13);
            emptyTv.setTextColor(Color.parseColor("#80FFFFFF"));
            emptyTv.setGravity(Gravity.CENTER);
            emptyTv.setLineSpacing(dpToPx(4), 1f);
            emptyTv.setPadding(dpToPx(20), dpToPx(60), dpToPx(20), dpToPx(20));
            channelListItems.addView(emptyTv);
        }

        channelDrawerCount.setText(showAll
                ? ("共 " + visibleDrawerIndices.size() + " 套")
                : (activeCat + " " + visibleDrawerIndices.size() + " 套"));
    }

    private void styleDrawerRow(LinearLayout row, boolean selected, boolean isFav) {
        TextView numTv = (TextView) row.getChildAt(0);
        TextView nameTv = (TextView) row.getChildAt(1);
        TextView liveTv = (TextView) row.getChildAt(2);
        TextView favTv = (TextView) row.getChildAt(3);
        if (selected) {
            row.setBackgroundResource(R.drawable.bg_channel_item_selected);
            numTv.setTextColor(Color.parseColor("#CC0B0F19"));
            nameTv.setTextColor(Color.parseColor("#FF0B0F19"));
            nameTv.setTypeface(null, Typeface.BOLD);
            nameTv.setSelected(true);
            liveTv.setTextColor(Color.parseColor("#FF065F46"));
            favTv.setTextColor(Color.parseColor(isFav ? "#FF0B0F19" : "#800B0F19"));
        } else {
            row.setBackgroundColor(Color.TRANSPARENT);
            numTv.setTextColor(Color.parseColor("#80FBBF24"));
            nameTv.setTextColor(Color.parseColor("#EBFFFFFF"));
            nameTv.setTypeface(null, Typeface.NORMAL);
            nameTv.setSelected(false);
            liveTv.setTextColor(Color.parseColor("#FF34D399"));
            favTv.setTextColor(Color.parseColor(isFav ? "#FFFBBF24" : "#4DFFFFFF"));
        }
    }

    private void showChannelList() {
        cancelZapPreview(false);
        hideQuickControlBar();
        handler.removeCallbacks(hideChannelHint);
        channelHintBox.animate().cancel();
        channelHintBox.setVisibility(View.GONE);
        channelHintBox.setAlpha(1f);

        // 若上次选择的分类不含当前正在播放的频道，自动切到「全部」确保一打开就看到正在看的台
        Channel curCh = ChannelCatalog.CHANNELS.get(channelIndex);
        String activeCat = DRAWER_CATEGORIES[selectedCategoryIndex];
        boolean curInActiveCat = CAT_ALL.equals(activeCat)
                || (CAT_FAVORITES.equals(activeCat) && isFavoriteChannel(channelIndex))
                || activeCat.equals(curCh.category);
        if (!curInActiveCat) {
            selectedCategoryIndex = 1; // 全部
        }

        renderCategoryTabs();
        rebuildDrawerListItems(true);

        channelDrawer.animate().cancel();
        channelDrawer.setAlpha(0f);
        channelDrawer.setTranslationX(-dpToPx(20));
        channelDrawer.setVisibility(View.VISIBLE);
        channelDrawer.animate().alpha(1f).translationX(0f).setDuration(160L).start();
        channelListVisible = true;
        updateListHighlight(false);
        resetDrawerAutoHide();
    }

    private void hideChannelList() {
        handler.removeCallbacks(autoHideDrawerRunnable);
        cancelDrawerOkLongPress();
        drawerOkDownSeen = false;
        drawerOkLongPressed = false;
        if (!channelListVisible) return;
        channelListVisible = false;
        channelDrawer.animate().cancel();
        channelDrawer.animate()
                .alpha(0f)
                .translationX(-dpToPx(16))
                .setDuration(130L)
                .withEndAction(() -> {
                    channelDrawer.setVisibility(View.GONE);
                    channelDrawer.setAlpha(1f);
                    channelDrawer.setTranslationX(0f);
                })
                .start();
    }

    /**
     * O(1) 增量更新列表高亮：仅刷新上一选中行与新选中行，消除低配盒子卡顿。
     */
    private void updateListHighlight(boolean smoothScroll) {
        if (visibleDrawerRows.isEmpty()) return;
        if (selectedListIndex < 0 || selectedListIndex >= visibleDrawerRows.size()) {
            selectedListIndex = 0;
        }
        if (lastHighlightedListIndex >= 0
                && lastHighlightedListIndex < visibleDrawerRows.size()
                && lastHighlightedListIndex != selectedListIndex) {
            int prevOrigIdx = visibleDrawerIndices.get(lastHighlightedListIndex);
            styleDrawerRow(visibleDrawerRows.get(lastHighlightedListIndex), false, isFavoriteChannel(prevOrigIdx));
        }

        int curOrigIdx = visibleDrawerIndices.get(selectedListIndex);
        LinearLayout curRow = visibleDrawerRows.get(selectedListIndex);
        styleDrawerRow(curRow, true, isFavoriteChannel(curOrigIdx));
        lastHighlightedListIndex = selectedListIndex;

        channelListScroll.post(() -> {
            int targetY = Math.max(0, curRow.getTop() - channelListScroll.getHeight() / 3);
            if (smoothScroll) {
                channelListScroll.smoothScrollTo(0, targetY);
            } else {
                channelListScroll.scrollTo(0, targetY);
            }
        });
    }

    private void selectChannelFromList() {
        if (selectedListIndex < 0 || selectedListIndex >= visibleDrawerIndices.size()) {
            hideChannelList();
            return;
        }
        int origIdx = visibleDrawerIndices.get(selectedListIndex);
        hideChannelList();
        commitLoadChannel(origIdx, false, null);
    }

    // ==================== 智能数字直跳（动态支持任意位数） ====================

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

    private void handleNumberBackspace() {
        if (pendingNumber.length() <= 1) {
            clearNumberInput();
            return;
        }
        pendingNumber.deleteCharAt(pendingNumber.length() - 1);
        refreshNumberInputPreview();
    }

    private void refreshNumberInputPreview() {
        if (sortedChannelIndices == null) buildSortedChannelList();
        if (numberInputTimeoutRunnable != null) {
            handler.removeCallbacks(numberInputTimeoutRunnable);
        }
        int totalChannels = sortedChannelIndices.size();
        int maxDigits = Math.max(2, String.valueOf(totalChannels).length());
        String numStr = pendingNumber.toString();
        int parsed = Integer.parseInt(numStr);
        numberInputHint.setText(numStr);
        if (parsed >= 1 && parsed <= totalChannels) {
            Channel previewCh = ChannelCatalog.CHANNELS.get(sortedChannelIndices.get(parsed - 1));
            numberInputPreview.setText(previewCh.name);
            numberInputPreview.setTextColor(Color.parseColor("#D9FFFFFF"));
        } else {
            numberInputPreview.setText("范围 1-" + totalChannels);
            numberInputPreview.setTextColor(Color.parseColor("#FFF87171"));
        }
        numberInputBox.setVisibility(View.VISIBLE);

        long delayMs;
        if (pendingNumber.length() >= maxDigits) {
            delayMs = 450L;
        } else if (parsed > 0 && parsed * 10 > totalChannels) {
            delayMs = 700L;
        } else {
            delayMs = 1500L;
        }

        numberInputTimeoutRunnable = this::confirmPendingNumberImmediately;
        handler.postDelayed(numberInputTimeoutRunnable, delayMs);
    }

    private void handleNumberInput(int digit) {
        if (sortedChannelIndices == null) buildSortedChannelList();
        int totalChannels = sortedChannelIndices.size();
        int maxDigits = Math.max(2, String.valueOf(totalChannels).length());
        if (pendingNumber.length() >= maxDigits) {
            pendingNumber.setLength(0);
        }
        pendingNumber.append(digit);
        refreshNumberInputPreview();
    }

    private void jumpToChannelNumber(int num) {
        if (sortedChannelIndices == null) buildSortedChannelList();
        if (num >= 1 && num <= sortedChannelIndices.size()) {
            int origIdx = sortedChannelIndices.get(num - 1);
            commitLoadChannel(origIdx, false, null);
            return;
        }
        showStatusToast("未找到频道 " + num + "（有效范围 1-" + sortedChannelIndices.size() + "）");
    }

    // ==================== 沉浸式全屏与域名规则 ====================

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

    /**
     * 仅允许官方广电页面域名发生顶层文档跳转，拦截广告/外链劫持（不放行纯 CDN 域名作为主框架跳转）。
     */
    private boolean isOfficialNavigationUrl(String url) {
        try {
            String host = new URI(url).getHost();
            if (host == null) return false;
            host = host.toLowerCase(Locale.ROOT);
            return host.equals("cctv.com") || host.endsWith(".cctv.com")
                    || host.equals("cntv.cn") || host.endsWith(".cntv.cn")
                    || host.equals("yangshipin.cn") || host.endsWith(".yangshipin.cn")
                    || host.equals("ysp.cctv.cn") || host.endsWith(".ysp.cctv.cn")
                    || host.equals("gxtv.cn") || host.endsWith(".gxtv.cn")
                    || host.equals("kankanews.com") || host.endsWith(".kankanews.com")
                    || host.equals("gdtv.cn") || host.endsWith(".gdtv.cn")
                    || host.equals("cztv.com") || host.endsWith(".cztv.com")
                    || host.equals("fjtv.net") || host.endsWith(".fjtv.net")
                    || host.equals("hebtv.com") || host.endsWith(".hebtv.com")
                    || host.equals("hebrts.cn") || host.endsWith(".hebrts.cn")
                    || host.equals("sxrtv.com") || host.endsWith(".sxrtv.com");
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
