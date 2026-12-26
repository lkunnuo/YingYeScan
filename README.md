# 映页扫描 · YingYeScan

用一台 Android 手机，把另一台手机上的多页内容拍成 PDF。让屏幕四边都入镜，等选框稳定，翻页后自动续拍。已有照片和 PDF 也可以转成扫描件。

[下载安装包](https://github.com/lkunnuo/YingYeScan/releases/latest) · [查看三页样例](docs/yingye-demo.pdf) · [测试记录](docs/TESTING.md) · [隐私说明](PRIVACY.md)

<p align="center">
  <img src="docs/camera.png" width="31%" alt="斜拍时相机自动标出手机屏幕四角">
  <img src="docs/convert.png" width="31%" alt="选页、裁边和扫描效果预览">
  <img src="docs/result.png" width="31%" alt="透视校正后的彩色扫描页">
</p>

上图为应用在 Android 模拟器中运行的截图。画面里的《摄影手记》由项目自带的测试脚本生成。[三页样例](docs/yingye-demo.pdf)由应用导入斜拍测试图、自动校正、裁边并转为彩色扫描后导出。

## 安装与升级

支持 Android 8.0 及以上版本，使用 Camera2 和 OpenCV 在本机处理。前往 [Releases](https://github.com/lkunnuo/YingYeScan/releases) 选择一个 APK。

| 安装包 | 适用场景 |
| --- | --- |
| `YingYeScan-1.2.0-arm64.apk` | 小米 CC9e 等 64 位 ARM 手机，安装包较小 |
| `YingYeScan-1.2.0-universal.apk` | 不确定处理器架构时使用。包含 ARM64、ARMv7、x86 和 x86_64 |

**已有文档请直接覆盖安装。** 1.2.0 沿用早期版的包名 `cn.yingye.scan` 和发布签名。若系统提示签名冲突，请保留现有应用，先备份重要文档。卸载应用或清除数据会同时删除应用内保存的原图和文档。自行编译的调试版使用不同签名。

## 连拍另一台手机

1. 在右上角「拍摄设置 → 扫描对象」选择被拍屏幕的比例。默认适配 iPhone 17 Pro Max，也可按设备的实际分辨率自定义。纸张或卡片请选择「纸张 / 自由比例」。
2. 让四条边都进入画面，尽量让屏幕占满取景框。点一下远端靠中间的小字。机位固定后可锁框，支持手动对焦的设备还可锁焦。
3. 点「自动连拍」，等提示翻页再滑动。画面变化很小时可用音量键补拍。框选有误时，点「完成」再打开单页，在「裁剪」中拖动四角。
4. 检查页序，长按页面可移动或删除。选择「导出 PDF」，原比例适合手机阅读，A4 带白边、适合打印。

常用模式有极速、高清、净白、原色。斜拍景深为实验功能，需要相机支持手动控制，拍摄期间请保持两台设备不动。软件会检查辅助帧是否与主帧一致。硬件能力不足时可使用单帧高清。

## 已拍页面转扫描

| 输入 | 入口 |
| --- | --- |
| 已有文档 | 左上角文档库 → 打开文档 → 转扫描 |
| 单页 | 打开页面 → 右上角「转扫描」 |
| 斜拍照片 | 相册图标或「导入」→ 照片 · 自动找边 |
| 原生截图 | 「导入」→ 图片 · 保留整张 |
| 已有 PDF | 「导入」→ PDF 转扫描 → 选择页码 |

在「选页」里输入 `1-3,5,8` 这样的范围。重复页码会合并，副本沿用原来的页序。彩色扫描保留图表，净白灰度适合浅色文字，黑白文字适合打印。按住「对比」检查效果，可同时裁掉状态栏、底栏和侧边黑线。**裁边会应用到全部选中页**，请先翻看边距不同的页面。

点「生成扫描件」后会建立一份独立的可编辑文档。中途取消不会改变原文档。PDF 导入会将所选页转换为图像，导出的 PDF 不包含原文件的文字层或链接，当前没有 OCR。

<p align="center">
  <img src="docs/pages.png" width="29%" alt="已拍页面的顺序">
  <img src="docs/export.png" width="29%" alt="成功保存 PDF 后可打开或分享">
</p>

## 画质与兼容性

- **斜拍时远端模糊**　靠近到能装下四角的位置，减小倾角，点远端对焦。透视校正可以还原形状，已失焦的笔画无法保证恢复。
- **横向条纹或彩纹**　先调整屏幕亮度、拍摄距离和角度。相机支持手动曝光时，可以试用「防条纹快门」。
- **自动连拍未触发**　移开遮住边缘的手指。稳定时间可以在 0.3、0.5 和 0.8 秒间切换。两页只有个别数字变化时建议手动补拍。
- **相机直出中断**　可在「拍摄兼容性」中改用兼容拍照。此模式从预览数据编码，输出分辨率可能较低。出现未保存提示后请重拍本页。
- **导出目录**　Android 10 及以上可直接保存到「下载 / 映页扫描」，也可使用系统文件选择器。旧版 Android 使用系统文件选择器。

## 构建

使用 JDK 17、Android SDK 35、Build Tools 35.0.0。项目包含 Gradle 8.9 Wrapper，Android Gradle Plugin 为 8.7.3。首次构建需下载依赖。

```sh
./gradlew :app:assembleDebug
./gradlew :app:lintRelease :app:assembleRelease
./gradlew -Parm64Only :app:assembleRelease
```

调试包位于 `app/build/outputs/apk/debug/`。Release 默认产出未签名 APK，两次 Release 构建使用同一输出路径，需要保留时请先复制上一份。发布私钥不在仓库内。

图像处理依赖 [OpenCV 4.13.0](https://github.com/opencv/opencv/tree/4.13.0)，[Apache License 2.0](app/src/main/assets/OpenCV-LICENSE.txt) 随包附带。其他依赖及项目代码的授权说明见 [NOTICE](NOTICE.md)。
