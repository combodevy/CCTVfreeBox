package com.example.cctvofficialnavigator;

final class Channel {
    static final String CAT_CCTV = "央视";
    static final String CAT_WEISHI = "卫视";
    static final String CAT_LOCAL = "地方";

    final String name;
    final String officialUrl;
    final String category;

    Channel(String name, String officialUrl, String category) {
        this.name = name;
        this.officialUrl = officialUrl;
        this.category = category;
    }
}
