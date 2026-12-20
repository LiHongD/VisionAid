# VisionAid 运行与演示指南（v0.3.6）

安装本工程构建的 APK 后，允许相机权限即可用随包的 **EfficientDet-Lite0（COCO 80 类）** 离线识别，例如人、汽车、公交车、椅子和餐桌。常见日用品可显示中文标注，通行障碍仍按决策规则触发语音和触觉提醒。内置模型的类别表没有门和楼梯。

若另外打包了可用的 **YOLOv8n-OIV7（601 类）** 模型和对应标签，应用优先使用它。模型加载失败时会改用内置模型。演示员视图的「模型」行显示正在使用的模型。相机帧在本地处理，应用无网络权限。

直接构建和手机复测见[步骤 3](#步骤-3构建与真机验证)。步骤 1 和 2 仅用于添加可选的 601 类模型。第 1 节和第 5 节记录 601 类方案的原有设计。

## 离线找我的东西

在主界面点「找我的东西」，或者通过 TalkBack 的避障操作区菜单进入。先站稳，再录入或寻找。寻物界面会暂停实时避障，随时可以返回避障或触发紧急求助。

1. 点「录入新物品」，输入或说出名称。语音输入使用支持 Android 12 及以上设备上的系统端侧中文识别，需要麦克风授权。若设备或中文离线语音不可用，可输入文字并从物品列表开找。
2. 把物品放在镜头前约 30 厘米处，尽量居中，使它占据取景中心。开始采集后缓慢转动物品，约六秒内记录 8～12 个不同视角。听到完成提示或感觉到双振后，可以在列表核对。长期不动、画面过暗或不同视角不足八个时，会提示重录。适当改变角度和背景可减少桌面纹理的干扰。
3. 点已录物品的「寻找」，或用「说物品名开找」。听到识别提示时，只调整手机镜头。高频快节奏提示物品投影更居中。有检测框时，框面积会影响振动强度。只有探索区域匹配时，应用使用较轻的触觉并报告区域。画面中手和目标的上下左右只是二维关系，无法判断两者深度。
4. 列表支持删除和重新录入。名称、归一化向量及一张 96×96 的前景缩略图存于应用私有且不参与备份的目录。相机原始帧不保存。端侧中文播报不可用时，改用屏幕提示、音效和振动。

外观相似的两件物品可能得分接近。钥匙等小物品通常需要进入探索框并占到足够的像素。框位置和面积只表示取景画面中的观测，不能据此判断实际距离、取物安全或通行条件。手部提示依赖可选的 YOLOv8n-OIV7 及其标签。内置 EfficientDet-Lite0 仍能提供常见物品候选，其类别表没有手部。

### 模型导出和部署

日常构建直接使用 `app/src/main/assets/models/personal_embedder.tflite` 随包的 FP16 模型。重新导出需要 Python 环境内已有 TensorFlow 2.16.1。脚本默认输出到该 APK 资产路径，使用 ImageNet 权重，并打印输入、输出与余弦自检结果。

```bash
# 已有官方 Keras 权重时，用本地文件完全离线导出
python tools/export_personal_embedder.py --weights /path/to/weights_mobilenet_v3_small_224_1.0_float_no_top_v2.h5

# 明确允许获取官方权重时，可使用 Keras 下载或复用已有缓存
python tools/export_personal_embedder.py --download-imagenet

# 可选 INT8，Pillow 和至少 8 张代表性的物品前景裁剪图需已就绪
python tools/export_personal_embedder.py --weights /path/to/weights.h5 --int8 --calibration-dir /path/to/crops --output /path/to/personal_embedder_int8.tflite
```

包括 INT8 选项在内，模型对 Android 暴露 FLOAT32 `[1,224,224,3]` RGB `[0,255]` 输入及 FLOAT32 `[1,576]` 输出。应用对输出做 L2 归一化。替换模型并重建后，旧物品模板会提示重新录入，避免比较来自不同模型的特征。

### 验证与真机调参

```bash
./gradlew --offline :perception:test :decision:test :feedback:test :app:testDebugUnitTest :app:assembleDebug
```

在设置中打开演示员视图后，寻物 HUD 显示目标名、最高余弦、候选数、特征提取耗时与单帧总耗时。参数集中在 `PersonalSearchConfig.kt`。初始匹配阈值 0.72，采用最佳两个模板得分的均值，连续两帧相近区域命中后锁定，漏一帧仅保留显示。最近五帧平均总耗时超过 140 ms 时从最多七个裁剪降到三个，保留探索区域，平均耗时低于 105 ms 再恢复。

1. 用手机开启飞行模式和 TalkBack，分别试用手动名称、列表和系统离线语音。拒绝麦克风权限或缺少中文离线语音时复查手动路径。重启后核对物品保留，再测试删除和重新录入。
2. 用杯子、钥匙串、药盒各录一次。保持静止复测重复视角不会保存。换背景、换光线、移动到画面边缘并加入外观相似的干扰品，记录命中与误报。遮住镜头后检查目标提示是否撤回。
3. 在原地把目标分别放在左、右、中间，检查声调、节奏和触觉。只转动或俯仰手机验证姿态提示。使用支持手部的可选模型时，再检查单手入画和遮挡，核对播报只描述二维相对位置。
4. 在候选多的画面检查耗时和三候选降级。返回避障后复查识别、播报、振动和原设置。也可用模拟求助验证寻物退出、倒计时、取消和返回。

## 避障方位与通行限制

语音里的左前、正前、右前以手机后置镜头为准。经过连续帧确认后，应用报告检测到的障碍及其方位。框横跨多个区域或两侧均有检测结果时，提示对应区域有障碍迹象。近距离前方受阻或两侧均有近处障碍时会提示先停下。对镜头正前方、类别置信度较高且框未被画面边缘截断的人或椅子，可以根据类别常见高度给出标明「单目粗估」的宽距离档。其他不具备条件的正前方目标会说明距离无法可靠估计。米制深度测量仍沿用单独的距离提示。

左右通道的宽度、连续地面、落差和镜头外的障碍都需要额外的观测。当前手机只有有限视角的目标框，受遮挡、弱光、漏检和手机朝向影响。调试时请区分「暂未确认障碍」与通行状态。识别失败或画质降级会提示先停下并告知无法判断绕行方向。路线演示会明确说明每一条播报都是模拟步骤。出行继续使用盲杖等日常定向行走辅具。

真机可在静止状态下依次把椅子放到镜头左前、正前、右前，再尝试两侧同时有障碍或遮住镜头。检查方位是否随目标变化、近处挡在正前时是否先说停下、画质恢复后低光提示是否消失。即使某一侧暂未检出目标，播报仍应保留对绕行方向的不确定性。

### 手机运动、步伐迹象与镜头参考

「启用步伐检测」需要 Android 10 及以上的身体活动权限。相机避障可独立运作。连续步伐会显示为「检测到连续步伐迹象」，手机同时转动时会并列说明。手持移动、权限缺失或信号过期时会显示对应的未确认状态。画面圆环只标记后置镜头的光轴参考；应用没有把手机朝向、步伐或加速度当作人的实际行进方向。传感器只在前台采集，不保存步数。

语音名称来自模型。分数不足时说「有障碍物，名称未确认」并保留危险等级和振动；有较强类别证据时也会说「疑似」。近期有连续步伐、手机未明显转动且画面正常时，镜头中央连续检出的明显物体可补充通用语音和一短振。补充提示不估算距离，不抢占已有障碍警报。镜头恒速平移、手持晃动、倒退、侧步或原地踏步仍可能产生模棱两可的传感器信号。真正的行进方向需要经过验证的设备位移、手机相对人体的朝向估计，以及遮挡和信号丢失时的置信度控制。[Android 运动传感器说明](https://developer.android.com/develop/sensors-and-location/sensors/sensors_motion)

受控真机测试可先保持双脚不动，只转动或平移手机，再在同行者协助下沿空地走几步并站定。站定后让同行者将椅子移入镜头中央，检查语音与振动。也可盖住镜头、拒绝身体活动权限或让类别分数较低的目标入画，检查未知状态和普通避障告警是否独立。

### 椅子与茶吧机之间的通道

手机端能判断检测框在画面中投影到哪里。画面中的间隔是像素距离，透视、手机偏转和两件物体处在不同深度都会改变它。椅脚、电线、透明障碍、台阶和遮挡后的区域可能没有检测框，地面也可能不在镜头里。默认 80 类模型没有专门的「茶吧机」类别；现场可能只检出椅子，或将茶吧机归为别的类别。

一侧确认障碍的检测框在画面上持续覆盖较多时，界面会描述这一点。重叠框只计算一次，跨过正中的框按左右分开计算。这个比较只反映画面覆盖；镜头朝向、物体大小与透视都会改变结果，因此提示不包含转向或行走指令。

画面两侧连续三帧各有检测框且中央无相关框时，界面显示两侧的检测证据，并提示「前方能否通行未确认」。当前送入决策层的任何中央检测框都可以撤回两侧观察，即使这个物品平时只画框。任一侧丢失、弱光、遮挡或识别失败也会撤回。单击听取当前状态。演示员视图提供独立的椅子和茶吧机模拟脚本；脚本里的间隔不对应真实步行路线。

要提供实际直行建议，需要校准的空间深度及其置信度、手机姿态和行进方向、连续地面与台阶／落差观测，以及连续一段路的宽度、头顶净空和动态障碍估计。规划时需要按使用者及其辅具留出余量；深度缺失、遮挡、移动目标预测不可靠时要回到通行未确认。深度 API 本身也会遇到缺失像素与低置信表面，可参阅 [ARCore 原始深度说明](https://developers.google.com/ar/develop/java/depth/raw-depth)。

先在静止且有人协助的环境对照测试：左右各放一个可识别物体，测量实际净宽并改变两物体的深度；随后在中央加入物体、遮住一侧、让物体离开画面和遮住镜头。记录现有版本的提示是否立即撤回，以及低矮障碍漏检时是否始终拒绝给出行走指令。后续具备通道测量能力后，再用标注了真实净宽、台阶、线缆、玻璃、动态障碍和遮挡的场景，检查误放行率、漏警率、提示延迟及失效回退；通过这一步后再安排定向行走专业人员参与的受控测试。

---

## 1. 本版变更一览

| 项目 | v0.2.0 | v0.3.0（本版） |
|---|---|---|
| 端侧模型 | EfficientDet-Lite0（COCO 90，int8，320 输入，4.4MB） | **YOLOv8n-OIV7**（OIV7 601 类，TFLite 单输出，默认 416 输入 FP16 权重，约 6MB） |
| 可识别类别 | 8 类障碍本体（20 条白名单 + 9 个扩展类） | **画面全标 601 类**；语音/触觉仍只播报影响通行的障碍 |
| 输出解析 | 写死 4 路输出（boxes/classes/scores/num） | 动态判定 `[1,4+nc,N]` / `[1,N,4+nc]` / `[1,N,6]` 三种布局；坐标单位自适应（归一化 / 像素）；支持 FP32/INT8/UINT8 输出反量化 |
| 新激活障碍类 | `STAIRS`/`DOOR` 占位但 COCO 无此类 | OIV7 原生 `Stairs`→`STAIRS`、`Door`→`DOOR` 正式生效（台阶播报附带“注意脚下”） |
| 预处理 | 旋转中间位图 + 缩放中间位图 + letterbox | 一次 Matrix 把源位图直接画到复用画布（旋转+letterbox 合并，少两次全帧拷贝） |
| 后处理 | 按类阈值 0.35–0.50 / NMS 0.50 / Top 10 | 统一阈值 **0.38** / 类无关 NMS **0.45** / Top **6** / 人体拆件忽略名单 |
| 画面标注 | 单行「名称 方位 距离 置信%」 | 主标签「中文名 87%」+ 第二行小字方位/距离；叠加层 2 帧确认 / 1 帧保留防闪；左下角 HUD（推理 ms / 检测 FPS），右上角「HUD」小按钮运行时开关（仅内存） |
| 旧资产 | `efficientdet_lite0.tflite`、`CocoLabelMapper.kt` | **已删除**；新增 `tools/export_yolov8n_oiv7.py` 一键导出脚本与标签生成工具 |
| 单元测试 | 102 个 | **124 个**（perception 10 / decision 42 / feedback 20 / app 52），全部通过 |

---

## 2. 工程结构

```
VisionAid/
├─ tools/
│  └─ export_yolov8n_oiv7.py              # 一键模型导出 + 标签生成 + TFLite 张量自检（Python，仅电脑端导出时用）
├─ perception/                            # 感知层契约（纯 Kotlin，零 Android 依赖）
│  └─ src/main/kotlin/com/visionaid/perception/
│     ├─ Contracts.kt                     # Detection 新增 voiceAlert / displayName；ObstacleClass 等本体
│     ├─ PerceptionSource.kt              # 感知源 / 检测器 / 双目 / ToF 抽象（眼镜端适配点）
│     └─ analysis/LumaQualityAnalyzer.kt  # 遮挡/弱光/过曝/模糊画质分类
├─ decision/                              # 决策层（纯 Kotlin，与硬件无关）
│  └─ src/main/kotlin/com/visionaid/decision/
│     ├─ DecisionEngine.kt                # 画质门控 → 语音分流 → 置信度 → 防抖 → 危险排序 → 冷却 → 路线仲裁
│     ├─ TemporalDebouncer.kt             # 连续 3 帧确认 + 滞回；按「类别 + rawLabel」区分具体物体轨迹
│     ├─ DecisionModels.kt                # ObstacleAlert 新增 rawLabel / displayName
│     ├─ AlertPhraseBuilder.kt            # 播报优先念具体中文名（长椅/轮椅/楼梯/门），台阶附“注意脚下”
│     └─ DangerPolicy / GeometryMappers / RouteGuidanceArbiter
├─ feedback/                              # 反馈层：TTS 播报队列（高危打断）+ 差异化触觉策略
└─ app/                                   # Android 端（Kotlin + Compose + CameraX + TFLite）
   └─ src/main/java/com/visionaid/assist/
      ├─ phone/perception/
      │  ├─ RecognitionConfig.kt          # ★ 全部可调参数集中在此（阈值/NMS/TopK/防抖/忽略名单/模型路径/HUD）
      │  ├─ OivLabelMapper.kt             # 601 类标签表加载、中文回退、忽略名单、障碍本体与语音分流映射
      │  ├─ YoloOutputDecoder.kt          # YOLO 单输出张量解码（三种布局、坐标自适应、缓存友好扫描）
      │  ├─ DetectionPostProcessor.kt     # 置信度 0.38 → 忽略名单 → 最小框 → 映射/分流 → 类无关 NMS 0.45 → Top6
      │  ├─ OverlayStabilizer.kt          # 画面叠加层轻量防抖（2 帧确认 / 1 帧保留）
      │  ├─ TfliteObstacleDetector.kt     # TFLite 端侧检测器（letterbox 一次绘制、缓冲复用、反量化）
      │  └─ CameraXPerceptionSource.kt    # CameraX 预览 + ImageAnalysis（KEEP_ONLY_LATEST）+ 画质门控
      ├─ ui/
      │  ├─ LiveAnnotationOverlay.kt      # 实时标注：两行标签、危险配色、稳定器、左下角性能 HUD
      │  ├─ DebugOverlay.kt               # 演示员高对比度视图（含 601 类阈值/NMS/防抖遥测）
      │  ├─ AssistScreen.kt               # 盲操作手势热区 + 右上角「HUD开/关」小按钮
      │  └─ DemoControlPanel / SettingsSheet / ...
      └─ src/main/assets/models/          # 模型与标签放置目录（见 assets/models/README.txt）
```

---

## 3. 构建与验证

### 步骤 1（可选）：在电脑上导出 601 类模型与标签

环境要求：Python 3.10+，首次导出需联网下载 `yolov8n-oiv7.pt` 及安装依赖：

```powershell
pip install ultralytics ai-edge-litert
```

在工程根目录执行：

```powershell
# 默认方案：Android TFLite / imgsz=416 / half=True（FP16 权重量化）/ 输出到 app/src/main/assets/models/
py -3 tools\export_yolov8n_oiv7.py
```

常用变体：

| 需求 | 命令 |
|---|---|
| 真机卡顿，改 320 输入重导 | `py -3 tools\export_yolov8n_oiv7.py --imgsz 320` |
| INT8 整型量化（需校准数据） | `py -3 tools\export_yolov8n_oiv7.py --int8 --data coco8.yaml` |
| 关掉 FP16 导出 FP32 | `py -3 tools\export_yolov8n_oiv7.py --no-half` |
| iOS CoreML（强制 `nms=True`） | `py -3 tools\export_yolov8n_oiv7.py --format coreml` |
| 其它端（ONNX / NCNN） | `py -3 tools\export_yolov8n_oiv7.py --format onnx` / `--format ncnn` |
| 追加自定义中文翻译 | `py -3 tools\export_yolov8n_oiv7.py --zh-extra my_zh.json` |
| 导出未翻译清单（待补中文） | 在命令末尾加 `--zh-template` → 生成 `labels_zh.todo.json` |

脚本会自动完成三件事：
1. 导出精简模型，并在末尾打印 **TFLite 自检**：输入/输出张量 shape、dtype、量化参数，坐标通道数值范围及「归一化 / 像素」判定；
2. 从 `model.names` 按原始索引 `0..600` 原样导出 `labels_en.json`（JSON 数组，绝无手写类别表）；
3. 基于内置中文词典生成 `labels_zh.json`（`{英文原名: 中文}`），未命中的标签由 App 运行时自动回退显示英文。

> 若本机没有安装 ultralytics，脚本会提示安装后退出。Android 工程可直接编译并使用内置模型。

### 步骤 2（可选）：把 601 类模型产物放到项目路径

脚本默认输出目录是 `app\src\main\assets\models\`。保留目录中的内置模型和标签，确认额外生成下列文件：

```
app/src/main/assets/models/
├─ yolov8n_oiv7_416_fp16.tflite   # 模型（320 版本为 yolov8n_oiv7_320_fp16.tflite；INT8 为 ..._int8.tflite）
├─ labels_en.json                 # 英文标签表（601 条，下标 = 类别 id）
├─ labels_zh.json                 # 中文映射表
└─ README.txt                     # 本目录说明
```

- 若使用了 `--imgsz 320` 或 `--int8`，请同步修改 `app/src/main/java/com/visionaid/assist/phone/perception/RecognitionConfig.kt` 中的 `MODEL_ASSET`（例如 `models/yolov8n_oiv7_320_fp16.tflite`）。
- 输入尺寸 416/320/448 等无需改代码：检测器按模型输入张量实际形状自动适配，`LetterboxTransform` 按形状计算缩放与填充。
- `app/build.gradle.kts` 已配置 `noCompress += "tflite"`（零拷贝 `openFd` 加载），无需改动。

### 步骤 3：构建与真机验证

```powershell
$env:JAVA_HOME="C:\Program Files\Java\jdk-21.0.12.1"
$env:ANDROID_HOME="D:\AndroidDev\sdk"
$env:GRADLE_USER_HOME="D:\AndroidDev\gradle-home"
cd VisionAid
.\gradlew.bat :app:assembleDebug :perception:test :decision:test :feedback:test :app:testDebugUnitTest --console=plain
```

- APK 产物：`app\build\outputs\apk\debug\app-debug.apk`，安装：`adb install -r app\build\outputs\apk\debug\app-debug.apk`
- 单测期望：`BUILD SUCCESSFUL`。构建会检查内置模型文件头及标签文件，防止再生成缺少识别资源的安装包。

真机验证清单：

| # | 操作 | 预期 |
|---|---|---|
| 1 | 首次启动，同意免责声明并允许相机权限 | 语音+文字说明安全免责声明；相机预览出现 |
| 2 | 在光线充足的地方依次对准椅子、人和车辆，稳住镜头片刻 | 画面显示框、中文名称和置信度；达到提醒距离及决策阈值的障碍触发相应提示。若启用了 601 类模型，可另外测试门和楼梯 |
| 3 | 镜头对准香蕉或杯子 | 检出后显示中文标签，普通物品只标注 |
| 4 | 双击暂停，再双击恢复；退出后重新打开 | 暂停时清除旧框，恢复后能重新检出 |
| 5 | 查看左下角 HUD | 显示「推理 xx ms · 检测 xx.x FPS」；点右上角「HUD开/HUD关」小按钮可运行时切换（仅内存，重启恢复默认开启） |
| 6 | 开演示员视图（设置中） | 检查「模型」行显示的当前模型及识别状态 |
| 7 | 遮住镜头 / 捂暗环境 | 语音播报“摄像头可能被遮挡，请检查镜头”/“光线过暗…”并跳过推理 |
| 8 | 盲操作：单击 / 双击 / 长按 / 四向滑动 | 单击重播或静音纠错本条、双击暂停/恢复检测、长按触发 5 秒可取消紧急求助倒计时、上下滑调语速、左滑切提醒距离、右滑静音 |
| 9 | 打开飞行模式重复步骤 2 | 功能完全一致：全程离线端侧推理（App 无 INTERNET 权限） |

---

## 4. 集中配置项（`RecognitionConfig.kt`）

| 配置 | 默认值 | 说明 |
|---|---|---|
| `MODEL_ASSET` | `models/yolov8n_oiv7_416_fp16.tflite` | 模型路径；换 320/INT8 版本只改这一行 |
| `LABELS_EN_ASSET` / `LABELS_ZH_ASSET` | `models/labels_en.json` / `models/labels_zh.json` | 标签表路径 |
| `NUM_THREADS` | `4` | TFLite CPU + XNNPACK 线程数（延迟与发热折中） |
| `CONF_THRESHOLD` | `0.38` | 16 类统一置信度阈值（低于丢弃） |
| `NMS_IOU_THRESHOLD` | `0.45` | **类别无关** NMS 的 IoU 阈值（跨类别合并，只留最高分） |
| `TOP_K` | `6` | 单屏最多绘制/播报目标数 |
| `MIN_BOX_SIDE` | `0.015` | 最小归一化框边长（约 640×480 下 10×7 像素），过滤噪点框 |
| `NORMALIZED_COORD_LIMIT` | `2.0` | 坐标单位自适应判据：单框坐标绝对值最大值 ≤ 2.0 视为归一化值（×输入尺寸），否则按像素 |
| `STABLE_CONFIRM_FRAMES` | `2` | 叠加层：同一近似位置连续出现 2 帧才显示 |
| `STABLE_KEEP_FRAMES` | `1` | 叠加层：已确认目标短暂丢失 1 帧内保留旧框 |
| `STABLE_IOU_THRESHOLD` | `0.30` | 叠加层跨帧关联的最小 IoU |
| `IGNORE_HUMAN_PARTS` / `IGNORED_RAW_LABELS` | `true` / 13 项 | OIV7 人体局部拆件忽略名单总开关与名单（Human eye/nose/mouth/ear/beard/hair/hand/arm/leg/foot/face/head/body），保留完整 `Person` |
| `SHOW_DEBUG_HUD` | `true` | 左下角性能 HUD 默认开关（运行时可点右上角按钮切换，不写设置持久化） |

运行时不可改的常量改动后重新编译即可；`OivLabelMapper.ignoreHumanPartsEnabled` 可在运行时/单测里临时关闭忽略名单。

---

## 5. 601 类升级要点

### 5.1 「画面全标，语音预警分流」

```
TFLite 单输出张量
   → YoloOutputDecoder     (布局判定 / 坐标自适应 / 每 anchor 最高分类别 / 忽略名单跳过)
   → DetectionPostProcessor(阈值 0.38 → 最小框 → OivLabelMapper.toObstacleClass → 类无关 NMS 0.45 → Top6)
        ├─ voiceAlert = true  → DecisionEngine 防抖/危险排序/播报（具体中文名）
        └─ voiceAlert = false → 仅 UI 画框（Detection.label = OTHER，不进入决策与播报）
```

- **进入语音/触觉预警通道的类别**（`OivLabelMapper.OBSTACLE_MAP`）：
  - `PERSON`：Person / Man / Woman / Boy / Girl
  - `VEHICLE`：Car / Bus / Truck / Van / Taxi / Ambulance / Motorcycle / Bicycle / Train
  - `STAIRS`：Stairs / Stairway / Escalator（播报追加“注意脚下”）
  - `DOOR`：Door / Door handle
  - `CHAIR`：Chair / Couch / Sofa / Bench / Wheelchair
  - `TABLE`：Table / Desk / Coffee table / Kitchen & dining room table / Dining table / Bedside table
  - `WALL_PILLAR`：Wall / Column
  - `OTHER`（具体名称播报）：Fire hydrant / Waste container / Suitcase / Cart / Dog / Cat / Traffic cone / Bollard / Barrier / Fence / Guard rail / Railing / Handrail / Stroller 等
- **只画框不预警**：其余 500+ 类普通物品（香蕉、领带、气球、冰箱、衣物、背景等）→ `label=OTHER`、`voiceAlert=false`、`displayName` 仍显示中文名（未命中回退英文）。
- **播报念具体名字**：`ObstacleAlert.displayName` 由检测器经 `OivLabelMapper.displayName()` 写入（如“长椅”“轮椅”“消防栓”“楼梯”），未命中回退障碍类通用名（如“障碍物”）。`DecisionEngine` 的冷却/去重/静音键升级为 `类别|原始标签(小写)|方位`（如 `CHAIR|bench|CENTER`），同类不同物体互不串轨迹、互不干扰冷却与静音。
- 决策层遇到 `voiceAlert=false` 的检测直接跳过，且**不计入** `suppressedByConfidence` / `pendingDebounceCount`。

### 5.2 准确率与误报相关处理

| 问题 | 处理 |
|---|---|
| 同一物体叠多个框（人/衣服/衬衫） | 类别无关 NMS（IoU ≥ 0.45 合并，忽略类别，只留置信度最高者） |
| 同物体多类别竞争 / 小框噪点 | 统一阈值 0.38 + 最小框 1.5% + Top6 |
| 拍到人时 Human eye/hand/face 小框刷屏 | 忽略名单在 NMS 之前过滤（13 项，可开关），保留完整 Person |
| 框坐标与预览错位 | letterbox 等比缩放 + 灰边 114 居中填充，解码后经 `LetterboxTransform.toFrameBox` 精确反映射回帧坐标（按相机旋转角摆正）；坐标单位归一化/像素自适应 |
| 画面标签乱闪 | 叠加层 `OverlayStabilizer`：2 帧确认 + 1 帧保留 + 同 rawLabel 关联 + Top6（决策层另有自己的 3 帧确认/3 帧释放防抖） |
| 中文显示缺失 | `labels_zh.json` 由脚本从内置词典生成；未命中自动回退英文原名；可用 `--zh-extra` 持续补词 |

### 5.3 普通手机防卡顿

- **预览与推理异步解耦**：CameraX `Preview` 与 `ImageAnalysis` 为独立 UseCase；分析在单独线程 `visionaid-analysis` 执行，预览渲染不被推理阻塞。
- **丢帧保实时**：`ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST`，上一帧未推理完成时新到达的相机帧直接丢弃，绝不排队堆积，始终只推理最新一帧。
- **缓冲区复用**：输入 letterbox 画布位图/Canvas/Matrix/Paint、输入直接 ByteBuffer、像素 `IntArray`、输出 ByteBuffer、输出 `FloatArray`、解码器 `bestScore/bestClass` 全部跨帧复用；每帧源位图画完立即 `recycle()`，不压缩、不落盘。
- **预处理合并**：旋转（`rotationDegrees`）+ letterbox 缩放用一次 `Matrix` 直接画到输入画布，不再创建旋转/缩放中间位图。
- **缓存友好扫描**：`[1,C,N]` 布局采用外层遍历类别 `c`、内层连续遍历 anchor `i` 维护每 anchor 最高分/类别索引；`ByteBuffer` 一次性拷贝进复用的 `FloatArray` 再扫描。
- **端侧可观测**：左下角 HUD 实时显示推理耗时 ms 与检测 FPS（右上角按钮可关）；演示员视图遥测行给出模型状态与参数。

---

## 6. 测试与验证

### 6.1 单元测试

| 模块 | 测试类 | 数量 | 覆盖重点 |
|---|---|---|---|
| perception | `BoundingBoxTest`、`LumaQualityAnalyzerTest` | 10 | IoU/裁剪；遮挡/弱光/过曝/模糊画质分类 |
| decision | `DecisionEngineTest` | 14 | 3 帧确认、危险排序、冷却、静音纠错键（新格式 `CHAIR|chair|CENTER`）、路线仲裁 |
| decision | `DecisionVoiceSplitTest`（新增） | 4 | `voiceAlert=false` 不产生警报/不计抑制；同类不同 rawLabel 独立键与名称；楼梯/门具体名播报+“注意脚下”；同类不同 rawLabel 不串防抖轨迹 |
| decision | `TemporalDebouncerTest`、`DangerPolicyTest`、`GeometryMappersTest`、`RouteGuidanceArbiterTest` | 24 | 防抖、滞回、危险政策、方位/距离映射、路线让路 |
| feedback | `AnnouncementQueueTest`、`HapticPolicyTest` | 20 | 播报队列、高危打断、震动节奏策略 |
| app | `LetterboxTransformTest` | 9 | 4:3/1:1/竖屏/16:9/416/320/448 的缩放填充与坐标反映射、填充区裁剪 |
| app | `DetectionPostProcessorTest` | 11 | 0.38 边界、Top6、类无关 NMS 0.45 跨类合并、忽略名单开关、语音分流映射、中文回退 |
| app | `OivLabelMapperTest`（新增） | 6 | JSON 解析（含 BOM/`\uXXXX` 转义/异常）、大小写不敏感、中文回退、忽略名单、障碍映射与 voiceAlert |
| app | `YoloOutputDecoderTest`（新增） | 8 | 三种布局判定（含 601 类真实 shape `[1,605,3549]`）、`[1,C,N]`/`[1,N,C]`/`[1,N,6]` 解码、归一化/像素坐标自适应、每 anchor 最高类、忽略名单、NaN/阈值 |
| app | `OverlayStabilizerTest`（新增） | 8 | 2 帧确认、单帧闪烁不显示、1 帧保留与恢复、跨标签隔离、低 IoU 重确认、TopK 截断、reset |
| app | `DecisionPipelineSimulationTest`、`ContactCodecTest` | 10 | 合成帧端到端（感知→决策→播报队列）危险升级与抢占、低置信/遮挡降级、路线仲裁；紧急联系人编解码 |
| app | `EfficientDetOutputDecoderTest`、`PreviewProjectionTest` | 4 | 打包标签与模型元数据索引一致、检测输出解码、语音分流和竖屏预览裁剪 |

### 6.2 已验证 / 未验证边界

- 从 APK 读取内置模型和标签，在电脑上对 35 张真实照片执行推理，检出公交车、人、椅子和餐桌；纯灰输入无检出。此项验证涵盖随包模型与标签，手机相机、播报、准确率和帧率仍需真机实测。

---

## 7. 故障排查

| 现象 | 原因与处理 |
|---|---|
| 状态显示“物体识别暂不可用” | 主界面摘要和演示员视图提供具体错误。确认使用了本工程新构建的 APK；如是相机帧处理错误，退出后重新进入再试 |
| 加入了 YOLO 模型，演示员视图仍显示 EfficientDet-Lite0 | 检查 `RecognitionConfig.MODEL_ASSET` 和标签文件名，导出 Android TFLite 版本。`VisionAidDetector` 日志会记录 YOLO 加载失败的原因 |
| 屏幕无框但 HUD 有 FPS | 确认演示员视图中的原始框是否被阈值过滤；检查 `CONF_THRESHOLD`；确认画面中有可识别物体 |
| 真机 FPS 偏低 | 先看 HUD 推理耗时；用 `--imgsz 320` 重导模型并改 `MODEL_ASSET`；或 `--int8` 导出量化模型（检测器已支持 INT8/UINT8 输出反量化） |
| 中文显示成英文 | 该 OIV7 标签不在内置中文词典中；用 `--zh-template` 导出清单，补翻译后用 `--zh-extra` 合并重导 `labels_zh.json` |
| 同一个物体仍出现多个框 | 检查两框 IoU 是否低于 0.45；可在 `RecognitionConfig` 适当下调 `NMS_IOU_THRESHOLD`（如 0.40），但过低会误删人群中的真实行人 |
| 人身上出现眼睛/手等小框 | 确认 `RecognitionConfig.IGNORE_HUMAN_PARTS = true` 且未把 `ignoreHumanPartsEnabled` 置 false |

---

## 8. 已知限制

1. **单目距离估算**：手机端无深度，距离由障碍类先验高度（针孔成像）估算，供分级提示而非精确测距；眼镜端双目/ToF 可通过 `Detection.distanceMeters` 直接覆盖。
2. **OIV7 与中文词典覆盖**：标签表 601 类完整导出，但内置中文词典只覆盖常用物体，其余回退英文原名（可用 `--zh-extra` 补全）。
3. **小目标与严重遮挡**：远距离小目标、严重遮挡或强烈逆光下仍可能漏检；画质门控会把过暗/过曝/模糊/遮挡帧降级为语音提示并跳过推理。
4. **先验高度近似**：`STAIRS` 先验高度 0.35m 会让画面中较高的楼梯区域估算偏近（倾向更高级别警示，属保守策略）；`Bench/Wheelchair` 归入 `CHAIR` 类按人体坐姿高度估算。
5. **仅 Android 手机端**：CoreML 导出分支（`nms=True`）已提供但未在 iOS 工程内验证；本工程不包含眼镜端实现。

---

## 9. 后续眼镜端迁移说明

三层解耦保持不变，迁移时只需替换感知层实现与反馈层 Sink：

- **感知层适配点**：
  - 眼镜端实现 `PerceptionSource`（可选 `DepthCapableSource`，双目用 `StereoDepthAdapter`、ToF 用 `TofDepthAdapter`），直接输出统一的 `PerceptionResult`；
  - 若沿用本 YOLO 模型：复用 `YoloOutputDecoder` / `DetectionPostProcessor` / `OivLabelMapper`（NPU 输出为 `[1,N,4+nc]` 或 `[1,N,6]` 时无需改解码器）；若换端到端 NMS 模型，仅 `END2END` 分支即用；
  - `TfliteObstacleDetector` 的 `BitmapFrameProvider` 可换成眼镜端原生帧缓冲；线程数（`NUM_THREADS`）可按 NPU 核数调整。
- **决策层零改动**：`DecisionEngine` / `TemporalDebouncer` / `DangerPolicy` / `RouteGuidanceArbiter` 不依赖硬件；`Detection.distanceMeters`（深度）优先于单目估算；新增 rawLabel 维度与 displayName 已写入统一 `ObstacleAlert`。
- **反馈层适配点**：`AnnouncementQueue` 的 `SpeechSink` 从 Android TTS 换成骨传导/开放式双耳空间音频 Sink（注意保持 `SpeechRequest.priority` 与 `key` 语义，高危可打断）；触觉策略 `HapticPolicy` 可映射到镜腿振动马达；镜腿触控输入映射到现有单击/双击/长按/滑动回调（`AssistCoordinator` 手势入口不变）。
- **隐私**：手机端与眼镜端共用「原始帧不落盘、不上传、端侧推理」约束；眼镜端可复用 `LumaQualityAnalyzer` 做画质降级。
