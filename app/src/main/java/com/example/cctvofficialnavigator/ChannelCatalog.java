package com.example.cctvofficialnavigator;

import java.util.Arrays;
import java.util.List;

/**
 * Only official China mainland broadcast web pages verified playable via direct CN network
 * (no proxy/VPN) are listed here; this app never hardcodes raw stream URLs.
 *
 * Major CCTV channels pair dual official portals (Yangshipin 1080P <-> CCTV.com) for automatic
 * failover when one portal applies program-specific copyright restrictions.
 */
final class ChannelCatalog {
    static final List<Channel> CHANNELS = Arrays.asList(
            // ==================== 央视 / CGTN / 教育 (33 套) ====================
            // CCTV-1 / CCTV-5 / CCTV-5+ 优先使用央视频 1080P 主源（覆盖剧集与体育赛事版权），保留央视网作为备用源
            new Channel("CCTV-1 综合",              "https://www.yangshipin.cn/tv/home?pid=600001859", Channel.CAT_CCTV, "", "https://tv.cctv.com/live/cctv1/"),
            new Channel("CCTV-2 财经",              "https://tv.cctv.com/live/cctv2/",                 Channel.CAT_CCTV, "", "https://www.yangshipin.cn/tv/home?pid=600001800"),
            new Channel("CCTV-3 综艺",              "https://www.yangshipin.cn/tv/home?pid=600001801", Channel.CAT_CCTV),
            new Channel("CCTV-4 中文国际（亚）",     "https://tv.cctv.com/live/cctv4/",                 Channel.CAT_CCTV, "", "https://www.yangshipin.cn/tv/home?pid=600001814"),
            new Channel("CCTV-4 中文国际（欧）",     "https://tv.cctv.com/live/cctveurope/index.shtml", Channel.CAT_CCTV),
            new Channel("CCTV-4 中文国际（美）",     "https://tv.cctv.com/live/cctvamerica/",           Channel.CAT_CCTV),
            new Channel("CCTV-5 体育",              "https://www.yangshipin.cn/tv/home?pid=600001818", Channel.CAT_CCTV, "", "https://tv.cctv.com/live/cctv5/"),
            new Channel("CCTV-5+ 体育赛事",          "https://www.yangshipin.cn/tv/home?pid=600001817", Channel.CAT_CCTV, "", "https://tv.cctv.com/live/cctv5plus/"),
            new Channel("CCTV-6 电影",              "https://www.yangshipin.cn/tv/home?pid=600001802", Channel.CAT_CCTV),
            new Channel("CCTV-7 国防军事",           "https://tv.cctv.com/live/cctv7/",                 Channel.CAT_CCTV, "", "https://www.yangshipin.cn/tv/home?pid=600004092"),
            new Channel("CCTV-8 电视剧",            "https://www.yangshipin.cn/tv/home?pid=600001803", Channel.CAT_CCTV),
            new Channel("CCTV-9 纪录",              "https://tv.cctv.com/live/cctvjilu/",              Channel.CAT_CCTV, "", "https://www.yangshipin.cn/tv/home?pid=600004078"),
            new Channel("CCTV-10 科教",             "https://tv.cctv.com/live/cctv10/",                Channel.CAT_CCTV, "", "https://www.yangshipin.cn/tv/home?pid=600001805"),
            new Channel("CCTV-11 戏曲",             "https://tv.cctv.com/live/cctv11/",                Channel.CAT_CCTV, "", "https://www.yangshipin.cn/tv/home?pid=600001806"),
            new Channel("CCTV-12 社会与法",          "https://tv.cctv.com/live/cctv12/",                Channel.CAT_CCTV, "", "https://www.yangshipin.cn/tv/home?pid=600001807"),
            new Channel("CCTV-13 新闻",             "https://tv.cctv.com/live/cctv13/",                Channel.CAT_CCTV, "", "https://www.yangshipin.cn/tv/home?pid=600001811"),
            new Channel("CCTV-14 少儿",             "https://tv.cctv.com/live/cctvchild/",             Channel.CAT_CCTV, "", "https://www.yangshipin.cn/tv/home?pid=600001809"),
            new Channel("CCTV-15 音乐",             "https://tv.cctv.com/live/cctv15/",                Channel.CAT_CCTV, "", "https://www.yangshipin.cn/tv/home?pid=600001815"),
            new Channel("CCTV-16 奥林匹克",          "https://tv.cctv.com/live/cctv16/",                Channel.CAT_CCTV, "", "https://www.yangshipin.cn/tv/home?pid=600098637"),
            new Channel("CCTV-16(4K) 奥林匹克",      "https://www.yangshipin.cn/tv/home?pid=600099502", Channel.CAT_CCTV),
            new Channel("CCTV-17 农业农村",          "https://tv.cctv.com/live/cctv17/",                Channel.CAT_CCTV, "", "https://www.yangshipin.cn/tv/home?pid=600001810"),
            new Channel("CCTV-4K 超高清",            "https://www.yangshipin.cn/tv/home?pid=600002264", Channel.CAT_CCTV),
            new Channel("CCTV-8K 超高清",            "https://www.yangshipin.cn/tv/home?pid=600156816", Channel.CAT_CCTV),
            new Channel("CCTV 风云剧场（限免）",      "https://www.yangshipin.cn/tv/home?pid=600099658", Channel.CAT_CCTV),
            new Channel("CCTV 第一剧场（限免）",      "https://www.yangshipin.cn/tv/home?pid=600099655", Channel.CAT_CCTV),
            new Channel("CCTV 怀旧剧场（限免）",      "https://www.yangshipin.cn/tv/home?pid=600099620", Channel.CAT_CCTV),
            new Channel("CGTN 英语新闻",             "https://www.yangshipin.cn/tv/home?pid=600014550", Channel.CAT_CCTV),
            new Channel("CGTN 法语频道",             "https://www.yangshipin.cn/tv/home?pid=600084704", Channel.CAT_CCTV),
            new Channel("CGTN 俄语频道",             "https://www.yangshipin.cn/tv/home?pid=600084758", Channel.CAT_CCTV),
            new Channel("CGTN 阿拉伯语频道",          "https://www.yangshipin.cn/tv/home?pid=600084782", Channel.CAT_CCTV),
            new Channel("CGTN 西班牙语频道",          "https://www.yangshipin.cn/tv/home?pid=600084744", Channel.CAT_CCTV),
            new Channel("CGTN 外语纪录频道",          "https://www.yangshipin.cn/tv/home?pid=600084781", Channel.CAT_CCTV),
            new Channel("中国教育电视台1套",          "https://www.yangshipin.cn/tv/home?pid=600171827", Channel.CAT_CCTV),

            // ==================== 全国省级卫视 (29 套) ====================
            // 央视频官方 1080P 直连 (25 套) + 广东/山西/福建官方台补齐 (4 套)
            new Channel("北京卫视",                  "https://www.yangshipin.cn/tv/home?pid=600002309", Channel.CAT_WEISHI),
            new Channel("东方卫视",                  "https://www.yangshipin.cn/tv/home?pid=600002483", Channel.CAT_WEISHI),
            new Channel("江苏卫视",                  "https://www.yangshipin.cn/tv/home?pid=600002521", Channel.CAT_WEISHI),
            new Channel("浙江卫视",                  "https://www.yangshipin.cn/tv/home?pid=600002520", Channel.CAT_WEISHI),
            new Channel("湖南卫视",                  "https://www.yangshipin.cn/tv/home?pid=600002475", Channel.CAT_WEISHI),
            new Channel("广东卫视",                  "https://www.yangshipin.cn/tv/home?pid=600002485", Channel.CAT_WEISHI),
            new Channel("深圳卫视",                  "https://www.yangshipin.cn/tv/home?pid=600002481", Channel.CAT_WEISHI),
            new Channel("大湾区卫视",                "https://www.gdtv.cn/tvchanneldetail/51",          Channel.CAT_WEISHI),
            new Channel("大湾区卫视（海外版）",       "https://www.gdtv.cn/tvchanneldetail/46",          Channel.CAT_WEISHI),
            new Channel("四川卫视",                  "https://www.yangshipin.cn/tv/home?pid=600002516", Channel.CAT_WEISHI),
            new Channel("山东卫视",                  "https://www.yangshipin.cn/tv/home?pid=600002513", Channel.CAT_WEISHI),
            new Channel("河南卫视",                  "https://www.yangshipin.cn/tv/home?pid=600002525", Channel.CAT_WEISHI),
            new Channel("湖北卫视",                  "https://www.yangshipin.cn/tv/home?pid=600002508", Channel.CAT_WEISHI),
            new Channel("安徽卫视",                  "https://www.yangshipin.cn/tv/home?pid=600002532", Channel.CAT_WEISHI),
            new Channel("辽宁卫视",                  "https://www.yangshipin.cn/tv/home?pid=600002505", Channel.CAT_WEISHI),
            new Channel("天津卫视",                  "https://www.yangshipin.cn/tv/home?pid=600152137", Channel.CAT_WEISHI),
            new Channel("重庆卫视",                  "https://www.yangshipin.cn/tv/home?pid=600002531", Channel.CAT_WEISHI),
            new Channel("黑龙江卫视",                "https://www.yangshipin.cn/tv/home?pid=600002498", Channel.CAT_WEISHI),
            new Channel("吉林卫视",                  "https://www.yangshipin.cn/tv/home?pid=610007058", Channel.CAT_WEISHI),
            new Channel("河北卫视",                  "https://www.yangshipin.cn/tv/home?pid=600002493", Channel.CAT_WEISHI),
            new Channel("山西卫视",                  "https://www.sxrtv.com/tv/",                       Channel.CAT_WEISHI),
            new Channel("福建东南卫视",              "https://www.yangshipin.cn/tv/home?pid=600002484", Channel.CAT_WEISHI),
            new Channel("海峡卫视",                  "https://live.fjtv.net/hxtv/",                     Channel.CAT_WEISHI),
            new Channel("江西卫视",                  "https://www.yangshipin.cn/tv/home?pid=600002503", Channel.CAT_WEISHI),
            new Channel("云南卫视",                  "https://www.yangshipin.cn/tv/home?pid=600190402", Channel.CAT_WEISHI),
            new Channel("贵州卫视",                  "https://www.yangshipin.cn/tv/home?pid=600002490", Channel.CAT_WEISHI),
            new Channel("广西卫视",                  "https://www.yangshipin.cn/tv/home?pid=600002509", Channel.CAT_WEISHI),
            new Channel("海南卫视",                  "https://www.yangshipin.cn/tv/home?pid=600002506", Channel.CAT_WEISHI),
            new Channel("新疆卫视",                  "https://www.yangshipin.cn/tv/home?pid=600152138", Channel.CAT_WEISHI),

            // ==================== 省级特色地方台 (34 套) ====================
            // 广西网络台 (DHYPlayer WebGL 全屏, 6 套)
            new Channel("广西新闻频道",              "https://tv.gxtv.cn/channel/channelivePlay_9dfd8600075811e9ba67e41f13b60c62.html", Channel.CAT_LOCAL, "广西"),
            new Channel("广西综艺旅游",              "https://tv.gxtv.cn/channel/channelivePlay_f3335975f9fe11e88bcfe41f13b60c62.html", Channel.CAT_LOCAL, "广西"),
            new Channel("广西都市频道",              "https://tv.gxtv.cn/channel/channelivePlay_fdbaf085f9fe11e88bcfe41f13b60c62.html", Channel.CAT_LOCAL, "广西"),
            new Channel("广西影视频道",              "https://tv.gxtv.cn/channel/channelivePlay_5e923d82058e11e9ba67e41f13b60c62.html", Channel.CAT_LOCAL, "广西"),
            new Channel("广西国际频道",              "https://tv.gxtv.cn/channel/channelivePlay_bfa17b64157f11e999f0e41f13b60c62.html", Channel.CAT_LOCAL, "广西"),
            new Channel("广西移动数字",              "https://tv.gxtv.cn/channel/channelivePlay_78dbfd44e6b74ab687204d2d8113cbf5.html", Channel.CAT_LOCAL, "广西"),

            // 上海看看新闻 (WebView 原生全屏, 5 套)
            new Channel("上海第一财经",              "https://live.kankanews.com/huikan?id=5",  Channel.CAT_LOCAL, "上海"),
            new Channel("上海都市频道",              "https://live.kankanews.com/huikan?id=4",  Channel.CAT_LOCAL, "上海"),
            new Channel("上海新纪实",                "https://live.kankanews.com/huikan?id=12", Channel.CAT_LOCAL, "上海"),
            new Channel("上海哈哈炫动",              "https://live.kankanews.com/huikan?id=9",  Channel.CAT_LOCAL, "上海"),
            new Channel("上海魔都眼",                "https://live.kankanews.com/huikan?id=11", Channel.CAT_LOCAL, "上海"),

            // 广东荔枝网 (ExoPlayer 原生硬解, 9 套)
            new Channel("广东珠江",                  "https://www.gdtv.cn/tvchanneldetail/44", Channel.CAT_LOCAL, "广东"),
            new Channel("广东体育",                  "https://www.gdtv.cn/tvchanneldetail/47", Channel.CAT_LOCAL, "广东"),
            new Channel("广东新闻",                  "https://www.gdtv.cn/tvchanneldetail/45", Channel.CAT_LOCAL, "广东"),
            new Channel("广东民生",                  "https://www.gdtv.cn/tvchanneldetail/48", Channel.CAT_LOCAL, "广东"),
            new Channel("广东影视",                  "https://www.gdtv.cn/tvchanneldetail/53", Channel.CAT_LOCAL, "广东"),
            new Channel("广东4K超高清",              "https://www.gdtv.cn/tvchanneldetail/16", Channel.CAT_LOCAL, "广东"),
            new Channel("广东少儿",                  "https://www.gdtv.cn/tvchanneldetail/54", Channel.CAT_LOCAL, "广东"),
            new Channel("嘉佳卡通",                  "https://www.gdtv.cn/tvchanneldetail/66", Channel.CAT_LOCAL, "广东"),
            new Channel("岭南戏曲",                  "https://www.gdtv.cn/tvchanneldetail/15", Channel.CAT_LOCAL, "广东"),

            // 浙江新蓝网 (ExoPlayer 原生硬解, 7 套)
            new Channel("浙江钱江都市",              "https://www.cztv.com/liveTV/102", Channel.CAT_LOCAL, "浙江"),
            new Channel("浙江经济生活",              "https://www.cztv.com/liveTV/103", Channel.CAT_LOCAL, "浙江"),
            new Channel("浙江教科影视",              "https://www.cztv.com/liveTV/104", Channel.CAT_LOCAL, "浙江"),
            new Channel("浙江民生休闲",              "https://www.cztv.com/liveTV/106", Channel.CAT_LOCAL, "浙江"),
            new Channel("浙江新闻",                  "https://www.cztv.com/liveTV/107", Channel.CAT_LOCAL, "浙江"),
            new Channel("浙江少儿",                  "https://www.cztv.com/liveTV/108", Channel.CAT_LOCAL, "浙江"),
            new Channel("之江纪录",                  "https://www.cztv.com/liveTV/112", Channel.CAT_LOCAL, "浙江"),

            // 福建海博TV (ExoPlayer 原生硬解, 2 套)
            new Channel("福建综合",                  "https://live.fjtv.net/zhpd/", Channel.CAT_LOCAL, "福建"),
            new Channel("福建新闻",                  "https://live.fjtv.net/xwpd/", Channel.CAT_LOCAL, "福建"),

            // 河北网络台 (ExoPlayer 原生硬解, 5 套)
            new Channel("河北经济生活",              "https://www.hebtv.com/19/19js/st/xdszb/index.shtml?index=1", Channel.CAT_LOCAL, "河北"),
            new Channel("河北都市",                  "https://www.hebtv.com/19/19js/st/xdszb/index.shtml?index=2", Channel.CAT_LOCAL, "河北"),
            new Channel("河北文旅体育",              "https://www.hebtv.com/19/19js/st/xdszb/index.shtml?index=3", Channel.CAT_LOCAL, "河北"),
            new Channel("河北少儿科教",              "https://www.hebtv.com/19/19js/st/xdszb/index.shtml?index=4", Channel.CAT_LOCAL, "河北"),
            new Channel("河北三农频道",              "https://www.hebtv.com/19/19js/st/xdszb/index.shtml?index=5", Channel.CAT_LOCAL, "河北")
    );

    private ChannelCatalog() { }
}
