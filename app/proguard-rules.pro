# 《译阅》R8 精准混淆与保留规则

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

# 领域模型数据类与枚举（枚举 name / valueOf() 被 SQLite 与 JSON 持久化读写）
-keep class com.yiyue.reader.domain.model.** { *; }
-keep enum com.yiyue.reader.domain.model.** { *; }
-keepclassmembers enum com.yiyue.reader.domain.model.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# AndroidX Biometric 生物识别认证（私密书架指纹/锁屏密码）
-keep class androidx.biometric.** { *; }
-dontwarn androidx.biometric.**

# OkHttp / Okio / Jsoup 精准告警屏蔽（不再粗暴全保留，充分释放 R8 瘦身空间）
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.jsoup.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn org.bouncycastle.**
