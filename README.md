# 文件盒子（FileBox）

Android 上的文件管理器。直接读写设备本地存储，也可连接 FTP / SFTP / WebDAV 远程目录；支持浏览、搜索、复制粘贴、压缩解压与接收其他应用分享的文件。

## 功能

- 文件浏览：列表显示名称、大小、修改时间；名称 / 日期 / 大小排序；当前目录即时搜索；路径面包屑与返回上级（各目录单独记住浏览位置，返回时回到原处）
- 多标签页：浏览器风格标签条 + 包围盒；各标签分别记住目录 / 滚动 / 选中，重启后恢复；长按标签可关闭 / 关闭其他
- 多选操作：复制、剪切、粘贴、删除、分享、重命名
- 粘贴同名冲突：覆盖 / 保留两者（自动加序号）/ 取消
- 解压同名冲突：覆盖 / 保留两者（自动加序号）/ 取消
- 压缩 / 解压缩：7z（默认）或 zip，支持分卷（.7z.001 / .zip.001～，任选一卷自动定位第一卷）；压缩后可分享
- 接收其他应用分享的文件（单个 / 多个），以及「用其他应用打开」
- 分享进来的文件保存前先确认命名；与已有文件重名时提示覆盖 / 保留两者
- 新建文件夹；重命名采用主名 + 后缀两段输入（主名过长自动换行，最多 5 行）
- 远程文件管理：FTP / SFTP / WebDAV，向导式连接、远程浏览、上传下载、新建 / 重命名 / 删除
- 玻璃拟态界面，深浅色主题跟随系统
- 全面屏 / 手势导航适配

## 环境要求

- 运行：Android 10（API 29）及以上
- 构建：JDK 17+、Android SDK Platform 37.2

## 构建

```bash
./gradlew assembleDebug
```

Release：

```bash
./gradlew assembleRelease
```

签名配置不随仓库分发。需要签名时，在 `~/.gradle/gradle.properties`（或环境变量）中配置：

```properties
FILEBOX_KEYSTORE_PATH=/path/to/release.keystore
FILEBOX_STORE_PASSWORD=...
FILEBOX_KEY_ALIAS=...
FILEBOX_KEY_PASSWORD=...
```

没有配置 keystore 时，`debug` 变体使用系统默认 debug 签名（可直接安装），`release` 变体产出 unsigned APK。

## 技术栈

| 模块 | 选型 |
| --- | --- |
| 语言 | Java + Kotlin |
| 界面 | Jetpack Compose + 传统 View（列表） |
| 玻璃效果 | [Kyant0 Backdrop](https://github.com/Kyant0/AndroidLiquidGlass) 2.0.2 |
| 压缩 | Apache Commons Compress 1.27.1 + XZ 1.10 |
| 远程连接 | Apache Commons Net 3.11.1（FTP）、JSch 0.2.21（SFTP）、OkHttp 4.12.0（WebDAV） |
| 最低版本 | API 29 |

## 第三方许可

- AndroidX / Jetpack Compose — Apache License 2.0
- Kyant0 Backdrop — Apache License 2.0
- Apache Commons Compress — Apache License 2.0
- XZ for Java — Public Domain
- Apache Commons Net — Apache License 2.0
- JSch (mwiede fork) — Revised BSD / ISC
- OkHttp — Apache License 2.0
- Material Components — Apache License 2.0

## 许可证

[MIT License](LICENSE)
