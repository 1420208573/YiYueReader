# 《译阅》R8 Full Mode 精准混淆与保留规则

# 保留源文件名与行号属性，便于结合 mapping.txt 还原线上崩溃栈
-keepattributes SourceFile,LineNumberTable
-keepattributes Signature,InnerClasses,EnclosingMethod

# WorkManager 通过反射实例化 Worker（含锁屏批量翻译 BatchTranslationWorker）
-keep class com.yiyue.reader.backend.worker.BatchTranslationWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# ViewModel 构造器在 R8 Full Mode 下显式保留，防止 viewModel() 反射创建失败
-keep class * extends androidx.lifecycle.ViewModel {
    public <init>(...);
}

# Room 与 WorkManager 内部数据库及 InputMerger 在 R8 Full Mode 下显式保留（通过反射实例化 *_Impl）
-keep class * extends androidx.room.RoomDatabase { *; }
-keep class com.yiyue.reader.backend.db.room.**_Impl { *; }
-keep class androidx.work.impl.WorkDatabase_Impl { *; }
-keep class * extends androidx.work.InputMerger {
    public <init>();
}

# Preferences DataStore 及其内置 Protobuf-Lite 消息类（防止 R8 Full Mode 破坏反射 schema 解析）
-keep class androidx.datastore.preferences.** { *; }
-keepclassmembers class * extends androidx.datastore.preferences.protobuf.GeneratedMessageLite {
    <fields>;
    <methods>;
}

# 领域模型仅保留枚举（枚举 name / valueOf() 被 SQLite 与 JSON 持久化读写），普通数据类全面放开给 R8 Full Mode 优化合并
-keep enum com.yiyue.reader.domain.model.** { *; }
-keepclassmembers enum com.yiyue.reader.domain.model.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# kotlinx.serialization（含类型安全路由、API、站点规则、备份与设置 DTO）在 R8 Full Mode 下保留生成的序列化器
-keep,includedescriptorclasses class com.yiyue.reader.ui.YiYueRoute** { *; }
-keep,includedescriptorclasses class com.yiyue.reader.**$$serializer { *; }
-keepclassmembers class com.yiyue.reader.** {
    *** Companion;
}
-keepclasseswithmembers class com.yiyue.reader.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# AndroidX Biometric 自带官方 consumer proguard 规则，无需全包 -keep，仅保留告警屏蔽
-dontwarn androidx.biometric.**

# OkHttp / Okio / Jsoup 精准告警屏蔽（充分释放 R8 Full Mode 瘦身空间）
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.jsoup.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn org.bouncycastle.**
