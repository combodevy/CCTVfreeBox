package com.example.cctvofficialnavigator;

final class Channel {
    static final String CAT_CCTV = "央视";
    static final String CAT_WEISHI = "卫视";
    static final String CAT_LOCAL = "地方";

    final String name;
    final String officialUrl;
    final String category;
    final String group;
    final String backupUrl;

    Channel(String name, String officialUrl, String category) {
        this(name, officialUrl, category, "", "");
    }

    Channel(String name, String officialUrl, String category, String group) {
        this(name, officialUrl, category, group, "");
    }

    Channel(String name, String officialUrl, String category, String group, String backupUrl) {
        this.name = name;
        this.officialUrl = officialUrl;
        this.category = category;
        this.group = group != null ? group : "";
        this.backupUrl = backupUrl != null ? backupUrl : "";
    }

    boolean hasBackup() {
        return backupUrl != null && !backupUrl.isEmpty();
    }

    String getActiveUrl(boolean useBackup) {
        return (useBackup && hasBackup()) ? backupUrl : officialUrl;
    }

    static String describeSource(String url) {
        if (url == null) return "官方源";
        String lc = url.toLowerCase(java.util.Locale.ROOT);
        if (lc.contains("yangshipin.cn")) return "央视频";
        if (lc.contains("tv.cctv.com")) return "央视网";
        if (lc.contains("gdtv.cn")) return "荔枝网";
        if (lc.contains("cztv.com")) return "新蓝网";
        if (lc.contains("gxtv.cn")) return "广西台";
        if (lc.contains("kankanews.com")) return "看看新闻";
        if (lc.contains("fjtv.net")) return "海博TV";
        if (lc.contains("hebtv.com") || lc.contains("hebrts.cn")) return "河北台";
        if (lc.contains("sxrtv.com")) return "黄河台";
        return "官方源";
    }
}
