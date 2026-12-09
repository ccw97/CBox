#############################################
#
# 对于一些基本指令的添加
#
#############################################
-optimizationpasses 5
-dontusemixedcaseclassnames
-dontskipnonpubliclibraryclasses
-dontskipnonpubliclibraryclassmembers
-dontpreverify
-verbose
-printmapping proguardMapping.txt
-optimizations !code/simplification/cast,!field/*,!class/merging/*
-keepattributes *Annotation*,InnerClasses
-keepattributes EnclosingMethod, InnerClasses
-keepattributes *Annotation*
-keepattributes Signature
-keepattributes LineNumberTable
-renamesourcefileattribute SourceFile

# 重新包装所有重命名的包并放在给定的单一包中
-flattenpackagehierarchy androidx.base

# 将包里的类混淆成n个再重新打包到一个统一的package中  会覆盖flattenpackagehierarchy选项
-repackageclasses androidx.base

# 把混淆类中的方法名也混淆了
-useuniqueclassmembernames
#############################################
#
# Android开发中一些需要保留的公共部分
#
#############################################

# 保留我们使用的四大组件，自定义的Application等等这些类不被混淆
# 因为这些子类都有可能被外部调用
-keep public class * extends android.app.Activity
-keep public class * extends android.app.Application.**
-keep public class * extends android.app.Service
-keep public class * extends android.content.BroadcastReceiver
-keep public class * extends android.content.ContentProvider
-keep public class * extends android.app.backup.BackupAgentHelper
-keep public class * extends android.preference.Preference
-keep public class * extends android.view.View
-keep public class com.android.vending.licensing.ILicensingService.**

# 保留support下的所有类及其内部类
-keep class android.support.** {*;}
# 保留继承的
-keep public class * extends android.support.v4.**
-keep public class * extends android.support.v7.**
-keep public class * extends android.support.annotation.**

-keep class com.google.android.material.** { *; }
-dontwarn com.google.android.material.**
-dontnote com.google.android.material.**
-dontwarn androidx.**
-keep class androidx.** { *; }
-keep interface androidx.** { *; }
#-keep public class * extends androidx.**

-keep class org.xmlpull.v1.** {*;}

-dontwarn org.fourthline.cling.**
-keep class org.fourthline.cling.** { *; }

# 保留R下面的资源
-keep class **.R$* {*;}

# 保留本地native方法不被混淆
-keepclasseswithmembernames class * {
    native <methods>;
}

# 保留在Activity中的方法参数是view的方法，
# 这样以来我们在layout中写的onClick就不会被影响
-keepclassmembers class * extends android.app.Activity{
    public void *(android.view.View);
}

# 保留枚举类不被混淆
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# 保留我们自定义控件（继承自View）不被混淆
-keep public class * extends android.view.View{
    *** get*();
    void set*(***);
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
    public <init>(android.content.Context, android.util.AttributeSet, int);
}

-keep public class * extends androidx.recyclerview.widget.RecyclerView$LayoutManager{
    *** get*();
    void set*(***);
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
    public <init>(android.content.Context, android.util.AttributeSet, int);
}

-keep class com.orhanobut.hawk.** { *; }

# 保留Parcelable序列化类不被混淆
-keep class * implements android.os.Parcelable {
    public static final android.os.Parcelable$Creator *;
}

# 保留Serializable序列化的类不被混淆
-keepclassmembers class * implements java.io.Serializable {
    static final long serialVersionUID;
    private static final java.io.ObjectStreamField[] serialPersistentFields;
    !static !transient <fields>;
    !private <fields>;
    !private <methods>;
    private void writeObject(java.io.ObjectOutputStream);
    private void readObject(java.io.ObjectInputStream);
    java.lang.Object writeReplace();
    java.lang.Object readResolve();
}

# 对于带有回调函数的onXXEvent、**On*Listener的，不能被混淆
-keepclassmembers class * {
    void *(**On*Event);
    void *(**On*Listener);
}
#xwalk
-keep class org.xwalk.core.** { *; }
-keep class org.crosswalk.engine.** { *; }
-keep class org.chromium.** { *; }
-dontwarn android.view.**
-dontwarn android.media.**
-dontwarn org.chromium.**
#okhttp
-dontwarn okhttp3.**
-keep class okhttp3.**{*;}
#okio
-dontwarn okio.**
-keep class okio.**{*;}
#loadsir
-dontwarn com.kingja.loadsir.**
-keep class com.kingja.loadsir.** {*;}
#gson
# Gson specific classes
-dontwarn sun.misc.**
#-keep class com.google.gson.stream.** { *; }
# Application classes that will be serialized/deserialized over Gson
-keep class com.google.gson.examples.android.model.** { <fields>; }
# Prevent proguard from stripping interface information from TypeAdapter, TypeAdapterFactory,
# JsonSerializer, JsonDeserializer instances (so they can be used in @JsonAdapter)
-keep class * extends com.google.gson.TypeAdapter
-keep class * implements com.google.gson.TypeAdapterFactory
-keep class * implements com.google.gson.JsonSerializer
-keep class * implements com.google.gson.JsonDeserializer
# Prevent R8 from leaving Data object members always null
-keepclassmembers,allowobfuscation class * {
  @com.google.gson.annotations.SerializedName <fields>;
}
# Gson 通过字段名反序列化源站首页分类和影片列表。
-keepclassmembers class com.github.tvbox.osc.bean.AbsJson {
  <fields>;
}
-keepclassmembers class com.github.tvbox.osc.bean.AbsJson$* {
  <fields>;
}
-keepclassmembers class com.github.tvbox.osc.bean.AbsSortJson {
  <fields>;
}
-keepclassmembers class com.github.tvbox.osc.bean.AbsSortJson$* {
  <fields>;
}
# Gson 按字段名反序列化应用内更新的 update.json（release 混淆曾重命名字段导致解析失败）。
-keep class com.github.tvbox.osc.update.UpdateInfo {
  <fields>;
}
-keep,allowobfuscation,allowoptimization class * extends com.google.gson.reflect.TypeToken
#xstream
-keep class com.thoughtworks.xstream.converters.extended.SubjectConverter { *; }
-keep class com.thoughtworks.xstream.converters.extended.ThrowableConverter { *; }
-keep class com.thoughtworks.xstream.converters.extended.StackTraceElementConverter { *; }
-keep class com.thoughtworks.xstream.converters.extended.CurrencyConverter { *; }
-keep class com.thoughtworks.xstream.converters.extended.RegexPatternConverter { *; }
-keep class com.thoughtworks.xstream.converters.extended.CharsetConverter { *; }
-keep class com.thoughtworks.xstream.** { *; }
#eventbus
-keepclassmembers class * {
    @org.greenrobot.eventbus.Subscribe <methods>;
}
-keep enum org.greenrobot.eventbus.ThreadMode { *; }
# And if you use AsyncExecutor:
-keepclassmembers class * extends org.greenrobot.eventbus.util.ThrowableFailureEvent {
    <init>(java.lang.Throwable);
}
#bugly
-dontwarn com.tencent.bugly.**
-keep public class com.tencent.bugly.**{*;}
-keep class android.support.**{*;}

#dkplayer
-keep class com.dueeeke.videoplayer.** { *; }
-dontwarn com.dueeeke.videoplayer.**

# IjkPlayer
-keep class tv.danmaku.ijk.** { *; }
-dontwarn tv.danmaku.ijk.**

# ExoPlayer
-keep class com.google.android.exoplayer2.** { *; }
-dontwarn com.google.android.exoplayer2.**

# 实体类
#-keep class com.github.tvbox.osc.bean.** { *; }
#CardView
-keep class com.github.tvbox.osc.ui.tv.widget.card.**{*;}
#ViewObj
-keep class com.github.tvbox.osc.ui.tv.widget.ViewObj{
    <methods>;
}

-keep class com.github.catvod.Proxy { *; }
-keep class com.github.catvod.crawler.*{*;}
-keep class com.github.catvod.net.** { *; }
-keepclassmembers class com.github.tvbox.osc.base.App {
    public android.app.Activity getCurrentActivity();
}
-keep class com.github.tvbox.osc.bean.ProxyRule { *; }
-keep class com.github.tvbox.osc.util.net.** { *; }
# 迅雷下载模块
-keep class com.xunlei.downloadlib.** {*;}
# quickjs引擎
#-keep class com.github.tvbox.quickjs.** {*;}
-keep class com.whl.quickjs.** {*;}
# 支持影视的ali相关的jar
-keep class com.google.gson.**{*;}
# Zxing
-keep class com.google.zxing.**{*;}
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
# Cronet支持http3
-keep class com.google.net.cronet.**{*;}
-keep class org.chromium.net.**{*;}

# Nano
-keep class fi.iki.elonen.** { *; }

# Python支持
#-keep public class com.undcover.freedom.pyramid.** { *; }
#-dontwarn com.undcover.freedom.pyramid.**
#-keep public class com.chaquo.python.** { *; }
#-dontwarn com.chaquo.python.**

# ---- Sprint 1~3 新增模块: 持久化模型的混淆规则 ----
# 下列类通过 Gson(SourceIndex / Finding) 或 Java 序列化(Hawk: CacheTask / ConfigBean)
# 持久化, 类名与字段名会作为 JSON key 或写进对象流。默认 minify 会重命名它们, 导致:
  #   1) release 包读 assets/source_index.json 时字段全部落空 —— Github.queries / IndexSite 变空,
#      自动找源静默失效(parse() 用 fillDefaults() 兜底, 不抛异常, 日志还显示"已加载");
#   2) 跨版本升级时旧缓存 / 多配置反序列化失败(隐式 serialVersionUID 随类名与字段签名变化)。
# debug 包 minifyEnabled false, 故只在 release 暴露; 已用 java32Release 的 mapping.txt 核实。

# 内置源索引与找源结果: Gson 模型, 字段名即 JSON key
-keep class com.github.tvbox.osc.finder.SourceIndex { *; }
-keep class com.github.tvbox.osc.finder.SourceIndex$* { *; }
-keep class com.github.tvbox.osc.finder.Finding { *; }

# Hawk 持久化的 Serializable 模型: 类名与字段名必须跨版本稳定
-keep class com.github.tvbox.osc.bean.CacheTask { *; }
-keep class com.github.tvbox.osc.bean.ConfigBean { *; }

# ---- M1-A 新增: 集成 tvbox-dl 判据的算法层模型 ----
# 与上面同一条教训(§13.8): 这些类在 M2 会进入 report.json / 源缓存 / 直播记录,
# Gson 以字段名作 JSON key, 混淆后会在 release 包静默读空。先在此统一 keep。
-keep class com.github.tvbox.osc.finder.QualityScorer$QualityReport { *; }
-keep class com.github.tvbox.osc.finder.FlavorSupport$Result { *; }
-keep class com.github.tvbox.osc.finder.AssetRules$HostCheck { *; }
-keep class com.github.tvbox.osc.finder.AssetRules$Md5Ref { *; }
-keep class com.github.tvbox.osc.finder.LivePlaylistParser$LiveChannel { *; }
-keep class com.github.tvbox.osc.finder.LivePlaylistParser$ParseResult { *; }
-keep class com.github.tvbox.osc.finder.LiveProbeStats$ProbeItem { *; }
-keep class com.github.tvbox.osc.finder.LiveProbeStats$Summary { *; }
-keep class com.github.tvbox.osc.finder.RankKeys$LiveKey { *; }

# ---- M2 新增: 扫描报告的 Gson 模型 ----
# ScanReport 由 DeepScanManager.loadLastReport() 用 Gson.fromJson 还原,
# 字段即 JSON key。混淆后字段名变成 a/b/c, 历史报告会静默读成空值 —— 与 §13.8 同一病。
# 用 $* 覆盖 VodRecord / LiveRecord 两个内部记录类, 新增子模型时无需再补规则。
-keep class com.github.tvbox.osc.finder.ScanReport { *; }
-keep class com.github.tvbox.osc.finder.ScanReport$* { *; }
# 参数与结果行虽然不直接序列化, 但字段被 UI 按名字引用, 一并锁住避免 release 空显示
-keep class com.github.tvbox.osc.finder.ScanOptions { *; }
-keep class com.github.tvbox.osc.finder.ScanResultRow { *; }
-keep class com.github.tvbox.osc.finder.ScanPipeline$Outcome { *; }
-keep class com.github.tvbox.osc.finder.LocalSourceMerger$Result { *; }

# ---- WP3 新增: 线路探测的 Gson 模型(probe_report.json) ----
# 字段即 JSON key, 混淆后 release 包会静默读空 —— 与 §13.8 同一病。
-keep class com.github.tvbox.osc.finder.ProbeResult { *; }

# ---- S2/S3 新增: 播放期实测与反馈的 Gson 模型(独立 JSON 产物) ----
-keep class com.github.tvbox.osc.finder.PlaybackQuality { *; }
-keep class com.github.tvbox.osc.finder.QualityFeedback$Entry { *; }
-keep class com.github.tvbox.osc.bean.AbsSortXml { *; }
-keep class com.github.tvbox.osc.bean.MovieSort { *; }
-keep class com.github.tvbox.osc.bean.MovieSort$* { *; }
-keep class com.github.tvbox.osc.bean.Movie$* { *; }
