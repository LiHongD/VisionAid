VisionAid 端侧模型资产
===================

构建所需资产
------------

  efficientdet_lite0.tflite   内置 EfficientDet-Lite0，320×320 RGB UINT8。
  efficientdet_labels.tsv   COCO 类别索引与中文名称。90 行含 10 个占位，实际 80 类。
                            保留占位行以匹配模型元数据中的 labelmap.txt。

模型沿用本机 VisionAid 早期评估中的权重。
SHA-256 为 2e04c53bfeac0ac2a30c057c7e2a777594ce39baaac35a92f74fb1e8c4fc4e0b。
模型说明见 https://developers.google.com/edge/mediapipe/solutions/vision/object_detector#efficientdet-lite0_model_recommended

可选的 YOLOv8n-OIV7 资产
-----------------------

  yolov8n_oiv7_416_fp16.tflite   可选模型，缺失或加载失败时使用内置 EfficientDet。
  labels_en.json                 需要和使用的 YOLO 模型保持相同的类别顺序。
  labels_zh.json                 可选的英文到中文映射。

生成可选资产见项目运行指南和 tools/export_yolov8n_oiv7.py。
调整 YOLO 模型文件名见 RecognitionConfig.MODEL_ASSET。
模型和标签改动后需要重新构建 APK。

离线寻物特征模型
----------------

  personal_embedder.tflite       MobileNetV3Small，ImageNet 权重，FP16 存储。
                                 FLOAT32 224×224 RGB 输入（0～255），FLOAT32 576 维输出。

Android 对输出做 L2 归一化。导出和自检见 tools/export_personal_embedder.py。
替换模型后会提示用户重新录入已有物品。若缺少寻物模型，实时避障仍可使用。
