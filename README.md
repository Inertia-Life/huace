# 花册 HuaCe

花册是一个本地 Android 相册整理工具。用可缩放的网格找到照片，在单张界面用四向手势翻图、回收或移入相册。

[发布网站](https://inertia-life.github.io/huace/) · [下载 1.2.1 APK](https://github.com/Inertia-Life/huace/releases/download/v1.2.1/HuaCe-1.2.1.apk) · [使用说明](使用说明.md)

## 功能

- 按相册整理，支持网格缩放、按日期跳转、刷新回到首张和退出后续看。
- 清理和分类共用一个浏览页，可切换四向快捷键。清理方向可配置为翻图、回收或移入相册。
- 独立回收站支持预览、恢复、多选和全选删除。副本保存在本机，直到手动恢复或清理。
- 浏览网格和回收站支持滑动连选和连续取消。选择照片后，可批量整理或清理。「撤回」支持最后一次归类或回收，包含整批操作。
- 在 Android 12 及以上，完成系统授权后可免逐张确认回收或归类。第一次归类授权完成后会接着处理原来的照片。

## 安装与构建

支持 Android 11 及以上系统。同一签名的旧版可以覆盖安装。卸载花册或清除应用数据前，请先恢复回收站里要保留的照片。

在 Windows 上准备 JDK 17、Android SDK Platform 35 和 Build Tools 35.0.1，运行 `./Build.ps1`。可通过 `-SdkRoot` 和 `-JavaHome` 指定工具链，安装包输出到 `dist`。发布页由 `docs/` 目录提供。

## 演示图片

网站截图由 Android 15 模拟器运行花册录制。相册中的演示样片来自 Pexels，按其许可用于应用截图。

- [花间散步](https://www.pexels.com/photo/close-up-of-daisies-in-the-meadow-16923841/) · [湖上的午后](https://www.pexels.com/photo/tranquil-cabin-by-mountain-lake-in-summer-34020595/) · [日落与群山](https://www.pexels.com/photo/white-daisies-on-meadow-8570122/)
- [路边微光](https://www.pexels.com/photo/daisy-flowers-in-lush-green-grassy-meadow-28797896/) · [湖边木屋](https://www.pexels.com/photo/wooden-cabin-in-forest-by-lake-shore-10530007/) · [山间远足](https://www.pexels.com/photo/chamomile-flowers-near-mountain-under-white-clouds-8847217/)
- [白色野花](https://www.pexels.com/photo/chamomile-blooming-in-a-meadow-25217052/) · [林间倒影](https://www.pexels.com/photo/rustic-wooden-cabin-by-a-serene-forest-lake-32076880/) · [原野晚风](https://www.pexels.com/photo/red-poppies-on-meadow-18687161/)
- [秋日山屋](https://www.pexels.com/photo/rustic-cabin-amidst-vibrant-fall-foliage-40491716/) · [初夏草地](https://www.pexels.com/photo/white-daisies-on-meadow-23882648/) · [Pexels 许可](https://www.pexels.com/license/)

发布网站的楷书字形来自[霞鹜文楷](https://github.com/lxgw/LxgwWenKai)，以 HuaCe Kai 网页子集的形式按 [SIL OFL 1.1](docs/assets/font-OFL.txt) 使用。
