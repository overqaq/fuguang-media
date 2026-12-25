package com.github.catvod.net;

import okhttp3.Dns;
import okhttp3.OkHttpClient;

/**
 * D1/T1 垫片占位：jar 内部常直接调用 OkHttp.string(url) 等（refs §1/§4.1）。
 * 本迭代（T1 原型）只保证可编译与静态方法可解析；真实网络实现 D2 再接。
 */
public class OkHttp {

    public static Dns dns() {
        return null;
    }

    public static OkHttpClient client() {
        return null;
    }

    public static String string(String url) {
        return "";
    }
}
