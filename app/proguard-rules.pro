# 文件盒子 R8 规则（2026-10-24 开启 R8）

# 玻璃库：保守整包保留（Maven 组名是 io.github.kyant0，Java 包名是 com.kyant.backdrop）
-keep class com.kyant.backdrop.** { *; }

# 本 App 自身代码不混淆：体量很小，保留原名换来崩溃栈可读 + 避免任何反射/泛型擦除意外
-keep class com.example.filebox.** { *; }

# 保留行号，崩溃栈可读（release 出问题时便于定位）
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# commons-compress 的可选编解码依赖（brotli/zstd/osgi）没引入：只用 SevenZ + Zip，
# 这些是编译期可选引用，运行时不会走到，R8 告警压掉即可
-dontwarn org.brotli.**
-dontwarn com.github.luben.zstd.**
-dontwarn org.osgi.**
-dontwarn org.apache.commons.io.**

# JSch（SFTP）：库内部用 Class.forName 反射加载 com.jcraft.jsch.jce.* 实现类（Random 等），
# 被 R8 混淆/裁掉会 ClassNotFoundException → 用户侧只看到「无法连接服务器」（2026-12-27 真机实测），必须整包保留
-keep class com.jcraft.jsch.** { *; }
-dontwarn com.jcraft.jsch.**
