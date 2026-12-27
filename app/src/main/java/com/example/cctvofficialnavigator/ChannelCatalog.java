package com.example.cctvofficialnavigator;

import java.util.Arrays;
import java.util.List;

/** Only official CCTV web pages are listed here; this app never stores stream URLs. */
final class ChannelCatalog {
    static final List<Channel> CHANNELS = Arrays.asList(
            new Channel("CCTV-1 综合",              "https://tv.cctv.com/live/cctv1/"),
            new Channel("CCTV-2 财经",              "https://tv.cctv.com/live/cctv2/"),
            // CCTV-3/6/8/4K/8K/CGTN/限免剧场等在 tv.cctv.com 移动端会跳转空页或走受限流,
            // 统一使用央视频桌面端官方直播页: yangshipin.cn/tv/home?pid=*
            // 央视频桌面端流分两类:
            //   1) 标准清流 (.m3u8 非 _web.m3u8) → 拦截后切 ExoPlayer 原生硬解播放 (CCTV-6)
            //   2) _web.m3u8 → CMG WASM(cmg.worker.js) 解密为标准 MSE 喂给 <video>,
            //      留在硬件加速 WebView 内原生播放 + forceVisibleDetach 无边框全屏 (CCTV-3/8/4K/8K/CGTN/剧场)
            new Channel("CCTV-3 综艺",              "https://www.yangshipin.cn/tv/home?pid=600001801"),
            new Channel("CCTV-4 中文国际（亚）",     "https://tv.cctv.com/live/cctv4/"),
            new Channel("CCTV-4 中文国际（欧）",     "https://tv.cctv.com/live/cctveurope/index.shtml"),
            new Channel("CCTV-4 中文国际（美）",     "https://tv.cctv.com/live/cctvamerica/"),
            new Channel("CCTV-5 体育",              "https://tv.cctv.com/live/cctv5/"),
            new Channel("CCTV-5+ 体育赛事",          "https://tv.cctv.com/live/cctv5plus/"),
            new Channel("CCTV-6 电影",              "https://www.yangshipin.cn/tv/home?pid=600001802"),
            new Channel("CCTV-7 国防军事",           "https://tv.cctv.com/live/cctv7/"),
            new Channel("CCTV-8 电视剧",            "https://www.yangshipin.cn/tv/home?pid=600001803"),
            new Channel("CCTV-9 纪录",              "https://tv.cctv.com/live/cctvjilu/"),
            new Channel("CCTV-10 科教",             "https://tv.cctv.com/live/cctv10/"),
            new Channel("CCTV-11 戏曲",             "https://tv.cctv.com/live/cctv11/"),
            new Channel("CCTV-12 社会与法",          "https://tv.cctv.com/live/cctv12/"),
            new Channel("CCTV-13 新闻",             "https://tv.cctv.com/live/cctv13/"),
            new Channel("CCTV-14 少儿",             "https://tv.cctv.com/live/cctvchild/"),
            new Channel("CCTV-15 音乐",             "https://tv.cctv.com/live/cctv15/"),
            new Channel("CCTV-16 奥林匹克",          "https://tv.cctv.com/live/cctv16/"),
            new Channel("CCTV-16(4K) 奥林匹克",      "https://www.yangshipin.cn/tv/home?pid=600099502"),
            new Channel("CCTV-17 农业农村",          "https://tv.cctv.com/live/cctv17/"),
            new Channel("CCTV-4K 超高清",            "https://www.yangshipin.cn/tv/home?pid=600002264"),
            new Channel("CCTV-8K 超高清",            "https://www.yangshipin.cn/tv/home?pid=600156816"),
            new Channel("CCTV 风云剧场（限免）",      "https://www.yangshipin.cn/tv/home?pid=600099658"),
            new Channel("CCTV 第一剧场（限免）",      "https://www.yangshipin.cn/tv/home?pid=600099655"),
            new Channel("CCTV 怀旧剧场（限免）",      "https://www.yangshipin.cn/tv/home?pid=600099620"),
            new Channel("CGTN 英语新闻",             "https://www.yangshipin.cn/tv/home?pid=600014550"),
            new Channel("CGTN 法语频道",             "https://www.yangshipin.cn/tv/home?pid=600084704"),
            new Channel("CGTN 俄语频道",             "https://www.yangshipin.cn/tv/home?pid=600084758"),
            new Channel("CGTN 阿拉伯语频道",          "https://www.yangshipin.cn/tv/home?pid=600084782"),
            new Channel("CGTN 西班牙语频道",          "https://www.yangshipin.cn/tv/home?pid=600084744"),
            new Channel("CGTN 外语纪录频道",          "https://www.yangshipin.cn/tv/home?pid=600084781"),
            new Channel("广西新闻频道",               "https://tv.gxtv.cn/channel/channelivePlay_9dfd8600075811e9ba67e41f13b60c62.html"),
            new Channel("广西卫视",                   "https://tv.gxtv.cn/channel/channelivePlay_e7a7ab7df9fe11e88bcfe41f13b60c62.html")
    );

    private ChannelCatalog() { }
}
