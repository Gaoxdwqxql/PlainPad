# PlainPad

**PlainPad** 是一个轻量、纯粹、无广告的 Android 纯文本编辑器。对标 Windows 记事本：没有账号、没有云同步，正文默认只保存在本机。

- **包名**：`com.sunwenqing.plainpad`
- **技术栈**：Kotlin、AndroidX、ViewBinding、Material 3（XML 布局，无 Compose）
- **最低支持**：Android 7.0（API 24）
- **当前版本**：`1.2.1.1`（versionCode 9）

### 官网：[https://sunwe.dpdns.org/app/PlainPad/](https://sunwe.dpdns.org/app/PlainPad/)

---

## ✨ 核心特性

### 📝 编辑与多标签
- 多标签编辑，切换时保留光标、选区和滚动位置
- 撤销/重做、查找/替换、跳转到指定行
- 特殊字符插入与不可见字符标记
- 打字机按键音（可选，默认关闭）
- 自定义编辑器字体、字号、主题与全局主题色

### 📂 文件与编码
- 基于 SAF，通过系统文件选择器读写文件，支持从文件管理器/其他应用直接打开或分享
- 支持 UTF-8、UTF-16LE/BE、GB18030、GBK、GB2312、Big5、Shift_JIS、EUC-KR、Windows-1252、ISO-8859-1
- 自动探测编码；探测不准时可手动指定编码重新打开
- 二进制文件自动以只读十六进制/解码预览打开，不会按文本保存
- 20MB 读取上限；超长行会按显示行切分，避免单行拖垮渲染

### 🗂 书签与草稿
- 书签按**逻辑行**记录：自动换行不会产生重复书签
- 点击编辑区左侧留白加/删书签；长按留白或底部书签按钮打开书签页
- 书签支持跳转、逐条删除、全部清除，编辑时自动跟随文本偏移
- 草稿自动备份：停止输入约 2 秒后写入私有目录
- 底栏显示“草稿已备份”
- 更多菜单 → 草稿箱：查看、恢复、删除草稿
- 崩溃或异常退出后，下次启动可恢复未保存内容

### 🚀 大文件
- 100MB 级文本走按需读取，只保留稀疏行索引
- 大文件模式触发门槛提高到 **1000 万字符**或单行超过 **5 万字符**
- 20MB 单行文本按约 1KB 的显示行切分，绘制量只与可视区域有关
- 大文件仍保留阅读、跳转、沉浸阅读与滚动位置记忆

### 📖 沉浸阅读
- 左右滑动/点按翻页，上下拖动连续滚动
- 音量键、PageUp/PageDown 翻页
- 底部细进度条、自动隐藏控制条、保持屏幕常亮

### 🔐 密钥加密
- 更多菜单 → 加密当前文件，为已保存的 TXT 设置密钥
- AES-256-GCM + PBKDF2-HMAC-SHA1（210000 次迭代）
- 打开加密文件时自动识别并提示输入密钥
- 下载/保存后校验 SHA-256；密钥错误或文件损坏会明确提示
- 密码只存在当前进程内存；忘记密钥无法恢复
- 加密文件上限 20MB，不走自动保存/草稿/标签持久化

### 📦 版本与下载
- 版本信息实时读取 `https://api2.sunwe.dpdns.org/api/releases`
- 自动检查（每天最多一次）与手动检查
- 独立“版本与下载”页面：最新版本卡片、历史版本、搜索
- 下载渠道：
  - GitHub Releases 官方
  - 官网镜像
  - Pages 文件镜像（`https://plainpad-files.pages.dev`）
  - 蓝奏云（[下载页](https://plainpad.lanzoue.com/iJhAK4hnhmkj)，密码 `ppad`）
- 应用内下载并校验 SHA-256；只保存文件，不自动安装
- 镜像不可用时提示改用 GitHub

### 🎨 外观与辅助
- 墨水屏模式：黑白高对比、直角、无阴影
- 更多菜单显示项可配置
- 左下角状态栏统计项可多选配置
- Zalgo 组合字符限制开关
- 新手引导、帮助页、关于页、最近文件、开发者选项

---

## 🔒 权限与隐私

PlainPad 只声明一个普通权限：

```xml
<uses-permission android:name="android.permission.INTERNET" />
```

用途仅限：

- 检查版本更新
- 下载用户主动选择的 APK

不申请存储权限，不申请安装权限，不读取通讯录、位置、相机等。正文不会上传到任何服务器；仅在检查更新/下载时访问版本 API 或所选下载渠道。

所有文件读写通过 Android SAF 在本地完成；设置使用 SharedPreferences，崩溃日志和草稿保存在应用私有目录。

---

## 📥 下载

- [GitHub Releases](https://github.com/Gaoxdwqxql/PlainPad/releases)
- 官网：[https://sunwe.dpdns.org/app/PlainPad/](https://sunwe.dpdns.org/app/PlainPad/)
- 官网镜像：[PlainPad-v1.2.1.apk](https://sunwe.dpdns.org/download/file/PlainPad-v1.2.1.apk)
- Pages 镜像：[PlainPad-v1.2.1.apk](https://plainpad-files.pages.dev/PlainPad-v1.2.1.apk)
- 蓝奏云：[PlainPad-v1.2.1.apk](https://plainpad.lanzoue.com/iJhAK4hnhmkj)，密码 `ppad`

当前正式版：`v1.2.1.1`

安装说明：

1. 下载 `PlainPad-v*.apk`
2. 如果设备上安装过 Debug 版本，请先卸载，避免签名冲突
3. 覆盖安装不会清除原有笔记和设置

---

## 🛠 构建

环境：

- Android Studio 最新版（支持 AGP 9.3.0）
- JDK 17 或以上
- Gradle 9.5.0（项目自带 wrapper）

```bash
git clone https://github.com/Gaoxdwqxql/PlainPad.git
cd PlainPad
./gradlew :app:assembleDebug
```

正式包签名从环境变量读取：

```bash
PLAINPAD_KEYSTORE=/path/plainpad-release.jks
PLAINPAD_STORE_PASSWORD=...
PLAINPAD_KEY_ALIAS=key0
PLAINPAD_KEY_PASSWORD=...
./gradlew :app:assembleRelease
```

**注**：项目使用动态图标（`activity-alias`）。Android Studio 调试时请把 Run Configuration 的 Launch Options 设为 `Specified Activity`，填入 `com.sunwenqing.plainpad.MainActivity`。

---

## 📄 开源协议

本项目基于 [MIT License](LICENSE) 开源。
