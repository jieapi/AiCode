# Keep rules for release builds (R8/ProGuard).
# 适用本项目：Hilt + Room + kotlinx.serialization + Retrofit/Gson + Compose + Termux 终端。

# ---- 通用：保留注解、签名、内部类、泛型签名 ----
-keepattributes Signature
-keepattributes *Annotation*
-keepattributes EnclosingMethod
-keepattributes InnerClasses
-keepattributes SourceFile,LineNumberTable        # 保留崩溃栈行号

# ---- Retrofit + OkHttp ----
# Retrofit 通过反射读取 API 接口方法的注解，必须保留接口与签名。
-keep,allowobfuscation,allowshrinking interface retrofit2.Call
-keep,allowobfuscation,allowshrinking class retrofit2.Response
-keepattributes RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations
-keepclassmembers,allowshrinking,allowobfuscation interface * {
    @retrofit2.http.* <methods>;
}
-dontwarn retrofit2.**
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**

# ---- BouncyCastle (bcprov-jdk18on) ----
# AIEditorApp.registerBouncyCastle() 在启动时注册 BC Provider 供 sshj 做 X25519 密钥交换。
# BouncyCastleProvider 构造时通过反射动态加载 jcajce/jce 下的 *Mappings 类与各算法 SPI。
# 精确保留 Provider 及 SPI 反射包，避免 R8 误删抛 KeyStoreException: BKS not found，
# 同时允许 R8 裁剪 PQC(后量子密码学)、OpenPGP 等巨型无关模块以大幅缩减包体积。
-keep class org.bouncycastle.jce.provider.BouncyCastleProvider { *; }
-keep class org.bouncycastle.jcajce.provider.** { *; }
-keep class org.bouncycastle.jce.provider.** { *; }
-keep class org.bouncycastle.crypto.engines.** { *; }
-keep class org.bouncycastle.crypto.digests.** { *; }
-keep class org.bouncycastle.crypto.macs.** { *; }
-keep class org.bouncycastle.crypto.modes.** { *; }
-keep class org.bouncycastle.crypto.paddings.** { *; }
-dontwarn org.bouncycastle.**

# ---- Gson（Retrofit converter + AILogger 用 GsonBuilder 反射序列化）----
# Retrofit/Gson 通过反射读写 data class 字段，类名与字段名不可混淆/裁剪。
#
# 注意：不能用 `-keep class ...OpenAIModels*`！OpenAIModels.kt 只是 Kotlin 文件名，
# 里面真正的 DTO 类叫 ChatCompletionRequest/OpenAIChatMessage/AnthropicMessageRequest 等，
# 没有一个以 "OpenAIModels" 开头，ProGuard 的 `*` 只匹配类名后缀，不会保留整个文件里的类。
# 字段名一旦被混淆成 a/b/c，Gson 反射序列化发出的 JSON key 就全是乱码 → 服务端 400。
# 故直接 keep 整个 remote 包下所有 DTO 类及其字段。
-keep class com.aicode.feature.agent.data.remote.** { *; }
# 任何带 @SerializedName 的字段
-keepclassmembers class * {
    @com.google.gson.annotations.SerializedName <fields>;
}
# Gson 的 TypeAdapter / InstanceCreator
-keep class * implements com.google.gson.TypeAdapter
-keep class * implements com.google.gson.TypeAdapterFactory
-keep class * implements com.google.gson.JsonSerializer
-keep class * implements com.google.gson.JsonDeserializer
-keep,allowobfuscation class com.google.gson.reflect.TypeToken { *; }
# Gson 用 sun.misc.Unsafe（旧版）创建未初始化实例；保留构造器以免部分机型崩溃
-keepclassmembers class com.aicode.** {
    <init>();
}

# ---- kotlinx.serialization（编译期生成 $$serializer，运行时通过反射查找 Companion.serializer()）----
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
# 本项目所有 @Serializable 类的生成器
-keep,includedescriptorclasses class com.aicode.**$$serializer { *; }
-keepclassmembers class com.aicode.** {
    *** Companion;
}
-keepclasseswithmembers class com.aicode.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# ---- Hilt (Dagger) ----
-keep class dagger.hilt.** { *; }
-keep,allowobfuscation @dagger.hilt.android.HiltAndroidApp class *
-keep,allowobfuscation @dagger.hilt.android.lifecycle.HiltViewModel class *
-dontwarn dagger.hilt.**

# ---- Room ----
-keep class * extends androidx.room.RoomDatabase
-dontwarn androidx.room.paging.**
-keep class com.aicode.**.entity.** { *; }   # Room @Entity 不可混淆列名映射

# ---- Compose ----
-dontwarn androidx.compose.**

# ---- Shizuku（UserService 以 adb shell 身份执行命令）----
# UserService 实现类由 Shizuku 在 shell 进程中按类名反射加载，类名与构造器不可被混淆/裁剪。
-keep class com.aicode.feature.agent.domain.shizuku.ShizukuShellService { *; }
# AIDL 接口与 Stub 跨进程传递，保持不混淆。
-keep interface com.aicode.feature.agent.domain.shizuku.IShizukuShellService { *; }
-keep class com.aicode.feature.agent.domain.shizuku.IShizukuShellService$Stub { *; }
-keep class rikka.shizuku.** { *; }
-dontwarn rikka.shizuku.**

# ---- Termux terminal-emulator/view（native + JNI）----
-keep class com.termux.terminal.** { *; }
-keep class com.termux.view.** { *; }

# ---- Apache FtpServer / MINA（内置 FTP 服务端）----
# MINA 的 SimpleIoProcessorPool 用反射找 IoProcessor 实现的 (ExecutorService)/(Executor) 构造器
# （NioProcessor 只有 public NioProcessor(Executor)）。这些构造器无直接调用方，R8 优化掉后
# release 包开启内置 FTP 即报 "must have a public constructor with one ExecutorService parameter"。
-keepclassmembers class * implements org.apache.mina.core.service.IoProcessor {
    public <init>(...);
}
# R8 full mode 会把内置 FTP 的 UserManager 实现与无关的同形类横向合并成一个类，并删掉
# 接口上未被直接调用的 save/delete 等方法；合并后的类在真机上登录恒返回 530（debug 不混淆正常）。
# 整体 keep 用户表与登录链路上的用户/认证模型类，禁止合并、内联与方法删除。
-keep,allowobfuscation class com.aicode.feature.workspace.domain.remote.ftp.FtpServerUserManager { *; }
-keep,allowobfuscation interface org.apache.ftpserver.ftplet.UserManager { *; }
-keep,allowobfuscation class org.apache.ftpserver.usermanager.UsernamePasswordAuthentication { *; }
-keep,allowobfuscation class org.apache.ftpserver.usermanager.AnonymousAuthentication { *; }
-keep,allowobfuscation class org.apache.ftpserver.usermanager.impl.BaseUser { *; }

# ---- DataStore / security-crypto（内部反射）----
-dontwarn androidx.security.**

# ---- SnakeYAML / EdDSA 等第三方库在 Android 环境下的 JRE 缺失类告警忽略 ----
-dontwarn java.beans.**
-dontwarn sun.security.x509.**

# ---- jlatexmath（LaTeX 公式渲染）----
# jlatexmath 的宏系统在运行时用反射调用宏实现：MacroInfo 构造时
# Class.forName("org.scilab.forge.jlatexmath.NewCommandMacro") +
# getDeclaredMethod("executeMacro", TeXParser, String[])。所有 \newcommand / \newenvironment
# 定义的宏（含全部 \begin{...} 环境）都走这条路。R8 的 class merging 会把 NewCommandMacro
# 整个合并掉（mapping 里显示为 R8$$REMOVED$$CLASS$$0），forName 抛 ClassNotFoundException，
# MacroInfo.macro 保持 null，渲染时 Method.invoke NPE——release 包上所有带 \begin / 自定义宏的
# 公式空白，debug 不混淆故正常。整包保留类名与方法名，避免再被 interface 去虚化等优化破坏。
-keep class org.scilab.forge.jlatexmath.** { *; }
