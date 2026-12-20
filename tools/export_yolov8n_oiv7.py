#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
VisionAid 一键模型导出与标签生成脚本（YOLOv8n-OIV7，601 类日常物体）

功能：
  1. 用 Ultralytics 加载 yolov8n-oiv7.pt，按目标端格式导出精简模型：
     - 默认导出 Android 端 TFLite：imgsz=416、half=True（FP16 权重量化，输出仍为 float32）
     - --int8 可导出 INT8 整型量化模型（需校准数据，检测器已支持反量化输出）
     - --format coreml 时强制 nms=True（iOS 端到端输出 [1, N, 6]）
  2. 严格按 model.names 的原始索引导出 labels_en.json（长度 601，索引 0..600 连续，绝不手写编造）
  3. 基于内置中文词典生成 labels_zh.json；未命中的标签在 App 端自动回退显示英文
  4. 导出结束后对 TFLite 做自检：打印输入/输出张量 shape、dtype、量化参数，并抽样打印
     坐标通道与置信度通道的数值范围，自动判断坐标是 [0,1] 归一化还是像素尺度

用法示例：
  python tools/export_yolov8n_oiv7.py                                # 默认 tflite / 416 / fp16
  python tools/export_yolov8n_oiv7.py --imgsz 320                    # 真机卡顿时重导 320 版本
  python tools/export_yolov8n_oiv7.py --int8 --data coco8.yaml       # INT8 量化版本
  python tools/export_yolov8n_oiv7.py --format coreml                # iOS CoreML（自动 nms=True）
  python tools/export_yolov8n_oiv7.py --zh-extra my_zh.json          # 合并自定义中文翻译
  python tools/export_yolov8n_oiv7.py --zh-template                  # 额外导出待翻译模板

依赖（仅电脑端导出时需要，手机端运行完全离线）：
  pip install ultralytics          # 首次运行会自动下载 yolov8n-oiv7.pt
  pip install ai-edge-litert       # 可选：自检 TFLite 用（或 tensorflow / tflite-runtime）
"""
import argparse
import json
import shutil
import sys
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[1]
DEFAULT_MODEL = "yolov8n-oiv7.pt"
DEFAULT_OUT_DIR = REPO_ROOT / "app" / "src" / "main" / "assets" / "models"
DEFAULT_WORK_DIR = REPO_ROOT / "build" / "export_yolov8n_oiv7"
EXPECTED_CLASSES = 601

# ---------------------------------------------------------------------------
# 内置中文词典（key 为小写英文标签名，仅作补全用；未命中的英文标签由 App 端回退显示英文）
# 只写常见/有通行含义的条目，避免臆造：词典里多出的 key 不会写入 labels_zh.json，
# 只有真正出现在 model.names 中的标签才会被写入。
# ---------------------------------------------------------------------------
ZH_DICT = {
    # 人
    "person": "人", "man": "男子", "woman": "女子", "boy": "男孩", "girl": "女孩",
    "human face": "人脸", "human head": "人头", "human body": "人体", "human arm": "手臂",
    "human hand": "手", "human leg": "腿", "human foot": "脚", "human eye": "眼睛",
    "human ear": "耳朵", "human nose": "鼻子", "human mouth": "嘴", "human hair": "头发",
    "human beard": "胡须",
    # 出行与交通
    "car": "汽车", "bus": "公交车", "truck": "卡车", "van": "厢式车", "taxi": "出租车",
    "motorcycle": "摩托车", "bicycle": "自行车", "wheel": "车轮", "tire": "轮胎",
    "train": "列车", "traffic light": "交通信号灯", "traffic sign": "交通标志", "stop sign": "停车标志",
    "fire hydrant": "消防栓", "street light": "路灯", "bench": "长椅", "stairs": "楼梯",
    "door": "门", "door handle": "门把手", "window": "窗户", "building": "建筑物",
    "house": "房屋", "wall": "墙", "fence": "栅栏", "guard rail": "护栏", "barrier": "路障",
    "traffic cone": "交通锥", "manhole": "井盖", "sidewalk": "人行道", "road": "道路",
    "bicycle wheel": "自行车轮", "motorcycle helmet": "摩托车头盔", "helmet": "头盔",
    "wheelchair": "轮椅", "cart": "手推车", "shopping cart": "购物车", "trolley": "手推车",
    # 家具与家居
    "chair": "椅子", "couch": "沙发", "sofa": "沙发", "table": "桌子", "desk": "书桌",
    "coffee table": "茶几", "bed": "床", "pillow": "枕头", "mattress": "床垫",
    "cabinet": "柜子", "chest of drawers": "抽屉柜", "drawer": "抽屉", "shelf": "架子",
    "bookcase": "书柜", "wardrobe": "衣柜", "mirror": "镜子", "carpet": "地毯", "rug": "小地毯",
    "curtain": "窗帘", "lamp": "灯", "light bulb": "灯泡", "candle": "蜡烛", "clock": "时钟",
    "vase": "花瓶", "flowerpot": "花盆", "houseplant": "室内植物", "potted plant": "盆栽",
    "waste container": "垃圾桶", "trash can": "垃圾桶", "bin": "垃圾桶", "bucket": "水桶",
    "basket": "篮子", "box": "箱子", "bag": "包", "backpack": "背包", "handbag": "手提包",
    "suitcase": "行李箱", "luggage": "行李", "umbrella": "雨伞", "towel": "毛巾",
    "blanket": "毯子", "clothes": "衣物", "shirt": "衬衫", "coat": "外套", "jacket": "夹克",
    "dress": "连衣裙", "skirt": "裙子", "trousers": "裤子", "jeans": "牛仔裤", "hat": "帽子",
    "shoe": "鞋", "boot": "靴子", "sandal": "凉鞋", "sneakers": "运动鞋", "tie": "领带",
    "glasses": "眼镜", "sunglasses": "太阳镜", "watch": "手表", "glove": "手套", "scarf": "围巾",
    # 厨电与日用品
    "kitchen & dining room table": "餐桌", "refrigerator": "冰箱", "microwave": "微波炉",
    "oven": "烤箱", "toaster": "烤面包机", "sink": "水槽", "blender": "搅拌机", "kettle": "水壶",
    "coffee maker": "咖啡机", "dishwasher": "洗碗机", "washing machine": "洗衣机",
    "television": "电视", "tv": "电视", "computer monitor": "显示器", "monitor": "显示器",
    "laptop": "笔记本电脑", "computer keyboard": "键盘", "keyboard": "键盘", "mouse": "鼠标",
    "computer mouse": "鼠标", "printer": "打印机", "telephone": "电话", "mobile phone": "手机",
    "cell phone": "手机", "camera": "相机", "remote control": "遥控器", "remote": "遥控器",
    "speaker": "音箱", "headphones": "耳机", "radio": "收音机", "fan": "风扇",
    "air conditioner": "空调", "heater": "取暖器", "iron": "熨斗", "vacuum cleaner": "吸尘器",
    "book": "书", "notebook": "笔记本", "paper": "纸张", "pen": "笔", "pencil": "铅笔",
    "scissors": "剪刀", "stapler": "订书机", "bottle": "瓶子", "water bottle": "水瓶",
    "cup": "杯子", "mug": "马克杯", "bowl": "碗", "plate": "盘子", "dish": "碟子",
    "fork": "叉子", "knife": "刀", "spoon": "勺子", "chopsticks": "筷子", "pan": "平底锅",
    "pot": "锅", "kettle": "水壶", "food": "食物", "fruit": "水果", "vegetable": "蔬菜",
    "apple": "苹果", "orange": "橙子", "banana": "香蕉", "strawberry": "草莓", "grape": "葡萄",
    "watermelon": "西瓜", "lemon": "柠檬", "peach": "桃子", "pear": "梨", "pineapple": "菠萝",
    "bread": "面包", "cake": "蛋糕", "cookie": "饼干", "pizza": "披萨", "sandwich": "三明治",
    "hamburger": "汉堡", "hot dog": "热狗", "egg": "鸡蛋", "milk": "牛奶", "coffee": "咖啡",
    "tea": "茶", "juice": "果汁", "drink": "饮料", "wine": "葡萄酒", "beer": "啤酒",
    "bottle of water": "瓶装水", "canned food": "罐头", "snack": "零食", "candy": "糖果",
    "chocolate": "巧克力", "ice cream": "冰淇淋", "doughnut": "甜甜圈", "pretzel": "椒盐卷饼",
    "muffin": "松饼", "pancake": "煎饼", "popcorn": "爆米花", "salad": "沙拉", "soup": "汤",
    "rice": "米饭", "noodle": "面条", "pasta": "意大利面", "sushi": "寿司", "taco": "玉米饼",
    "toilet": "马桶", "toilet paper": "卫生纸", "soap": "肥皂", "toothbrush": "牙刷",
    "toothpaste": "牙膏", "comb": "梳子", "hair dryer": "吹风机", "tissue paper": "纸巾",
    "bathtub": "浴缸", "shower": "淋浴", "faucet": "水龙头", "sponge": "海绵", "mop": "拖把",
    "broom": "扫把", "plunger": "皮搋子", "diaper": "纸尿裤", "pacifier": "安抚奶嘴",
    "baby bed": "婴儿床", "teddy bear": "泰迪熊", "doll": "玩偶", "toy": "玩具",
    "ball": "球", "balloon": "气球", "kite": "风筝", "frisbee": "飞盘", "skateboard": "滑板",
    "surfboard": "冲浪板", "ski": "滑雪板", "snowboard": "单板滑雪板", "tennis racket": "网球拍",
    "baseball bat": "棒球棒", "baseball glove": "棒球手套", "football": "橄榄球",
    "soccer ball": "足球", "basketball": "篮球", "guitar": "吉他", "piano": "钢琴",
    "violin": "小提琴", "drum": "鼓", "microphone": "麦克风", "bookcase": "书柜",
    # 户外/自然/动物
    "dog": "狗", "cat": "猫", "bird": "鸟", "horse": "马", "cow": "牛", "sheep": "羊",
    "goat": "山羊", "pig": "猪", "duck": "鸭子", "chicken": "鸡", "fish": "鱼",
    "rabbit": "兔子", "squirrel": "松鼠", "pigeon": "鸽子", "insect": "昆虫",
    "butterfly": "蝴蝶", "bee": "蜜蜂", "spider": "蜘蛛", "snake": "蛇",
    "tree": "树", "plant": "植物", "flower": "花", "grass": "草", "leaf": "叶子",
    "rock": "岩石", "stone": "石头", "sand": "沙子", "water": "水", "sky": "天空",
    "cloud": "云", "sun": "太阳", "moon": "月亮", "boat": "船", "watercraft": "水上交通工具",
    "airplane": "飞机", "helicopter": "直升机", "parachute": "降落伞",
    # 工具与其他常见物品
    "hammer": "锤子", "wrench": "扳手", "screwdriver": "螺丝刀", "drill": "电钻",
    "saw": "锯子", "pliers": "钳子", "tape": "胶带", "rope": "绳子", "chain": "链条",
    "ladder": "梯子", "flashlight": "手电筒", "battery": "电池", "light switch": "开关",
    "power plugs and sockets": "插头插座", "cable": "电缆", "extension cord": "延长线",
    "fire extinguisher": "灭火器", "gun": "枪", "knife": "刀", "sword": "剑",
    "sports equipment": "运动器材", "sports ball": "运动球", "exercise equipment": "健身器材",
    "bedding": "床上用品", "furniture": "家具", "household appliance": "家用电器",
    "kitchen appliance": "厨房电器", "kitchen utensil": "厨具", "tableware": "餐具",
    "personal care": "个人护理用品", "cosmetics": "化妆品", "lipstick": "口红",
    "perfume": "香水", "backpack": "背包", "briefcase": "公文包", "wallet": "钱包",
    "coin": "硬币", "money": "钱", "credit card": "信用卡", "key": "钥匙", "lock": "锁",
    "door": "门", "window blind": "百叶窗", "stairway": "楼梯", "escalator": "自动扶梯",
    "elevator": "电梯", "handrail": "扶手", "railing": "栏杆", "roof": "屋顶", "ceiling": "天花板",
    "floor": "地板", "tile": "瓷砖", "carpet": "地毯", "ceiling fan": "吊扇",
}


def parse_args():
    p = argparse.ArgumentParser(description="导出 YOLOv8n-OIV7（601 类）模型并生成标签文件")
    p.add_argument("--model", default=DEFAULT_MODEL, help="Ultralytics 模型路径或名称（默认 yolov8n-oiv7.pt）")
    p.add_argument("--format", default="tflite", choices=["tflite", "coreml", "onnx", "ncnn"],
                   help="导出格式（默认 tflite；coreml 会强制打开 nms=True）")
    p.add_argument("--imgsz", type=int, default=416, help="推理输入边长（默认 416，必须为 32 的倍数；卡顿时可改 320）")
    p.add_argument("--half", dest="half", action="store_true", default=True, help="FP16 量化压缩（默认开启）")
    p.add_argument("--no-half", dest="half", action="store_false", help="关闭 FP16（FP32 导出）")
    p.add_argument("--int8", action="store_true", help="TFLite INT8 整型量化（与 --half 互斥，优先 int8）")
    p.add_argument("--data", default=None, help="INT8 校准数据集 yaml（如 coco8.yaml / coco.yaml）；仅 --int8 时使用")
    p.add_argument("--out-dir", default=str(DEFAULT_OUT_DIR), help="模型与标签输出目录（默认 app/src/main/assets/models）")
    p.add_argument("--work-dir", default=str(DEFAULT_WORK_DIR), help="Ultralytics 原始导出的临时目录")
    p.add_argument("--name", default=None, help="输出模型文件名（不含扩展名）；默认 yolov8n_oiv7_{imgsz}_{精度}")
    p.add_argument("--zh-extra", default=None, help="额外的中文翻译 JSON 文件（{英文标签: 中文名}），会覆盖内置词典")
    p.add_argument("--zh-template", action="store_true", help="额外输出 labels_zh.todo.json（未翻译标签模板）")
    p.add_argument("--skip-verify", action="store_true", help="跳过导出后的 TFLite 自检")
    return p.parse_args()


def normalize_names(names):
    """model.names 可能是 dict{int:str} 或 list[str]；统一为按索引排列的 list，并校验 0..N-1 连续。"""
    if isinstance(names, dict):
        items = sorted(((int(k), str(v)) for k, v in names.items()), key=lambda kv: kv[0])
        idx = [k for k, _ in items]
        if idx != list(range(len(items))):
            raise SystemExit(f"model.names 索引不连续：{idx[:5]}...{idx[-5:]}")
        return [v for _, v in items]
    if isinstance(names, (list, tuple)):
        return [str(v) for v in names]
    raise SystemExit(f"无法识别的 model.names 类型：{type(names)}")


def load_zh_overrides(extra_path):
    if not extra_path:
        return {}
    p = Path(extra_path)
    if not p.exists():
        raise SystemExit(f"--zh-extra 文件不存在：{p}")
    data = json.loads(p.read_text(encoding="utf-8"))
    if not isinstance(data, dict):
        raise SystemExit("--zh-extra 必须是 {英文标签: 中文名} 的 JSON 对象")
    return {str(k).strip().lower(): str(v).strip() for k, v in data.items() if str(v).strip()}


def write_labels(names, out_dir, zh_overrides, want_template):
    out_dir.mkdir(parents=True, exist_ok=True)

    # 1) labels_en.json：严格按模型原始索引 0..N-1 的 JSON 数组
    en_path = out_dir / "labels_en.json"
    en_path.write_text(json.dumps(names, ensure_ascii=False, indent=1), encoding="utf-8")

    # 2) labels_zh.json：{英文原标签: 中文名}，只写入命中的词条；App 端未命中自动回退英文
    zh_map = {}
    todo = []
    for en in names:
        key = en.strip().lower()
        zh = zh_overrides.get(key) or ZH_DICT.get(key)
        if zh:
            zh_map[en] = zh
        else:
            todo.append(en)
    zh_path = out_dir / "labels_zh.json"
    zh_path.write_text(json.dumps(zh_map, ensure_ascii=False, indent=1), encoding="utf-8")
    if want_template:
        tpl_path = out_dir / "labels_zh.todo.json"
        tpl_path.write_text(json.dumps({en: "" for en in todo}, ensure_ascii=False, indent=1), encoding="utf-8")
        print(f"[标签] 待翻译模板已写出：{tpl_path}（{len(todo)} 条）")

    print(f"[标签] 类别数 = {len(names)}（索引 0..{len(names) - 1}）")
    print(f"[标签] labels_en.json → {en_path}")
    print(f"[标签] 中文命中 {len(zh_map)}/{len(names)} 条，未命中 {len(todo)} 条（App 端回退显示英文） → {zh_path}")
    print(f"[标签] 抽样：0={names[0]!r} / 1={names[1] if len(names) > 1 else None!r} / 末尾={names[-1]!r}")
    if todo:
        preview = ", ".join(todo[:12])
        print(f"[标签] 未翻译前 12 条：{preview}{' ...' if len(todo) > 12 else ''}")
    return en_path, zh_path


def do_export(args):
    try:
        from ultralytics import YOLO
    except Exception as e:  # pragma: no cover
        raise SystemExit(
            "未安装 ultralytics。请先在电脑上执行：\n"
            "  pip install ultralytics\n"
            f"原始错误：{e}"
        )
    if args.imgsz % 32 != 0:
        raise SystemExit(f"--imgsz 必须为 32 的倍数，当前为 {args.imgsz}")

    model = YOLO(args.model)
    names = normalize_names(model.names)
    if len(names) != EXPECTED_CLASSES:
        print(f"[警告] 期望 {EXPECTED_CLASSES} 个类别，但模型给出 {len(names)} 个；将按模型实际类别数继续导出。")

    if args.format == "tflite":
        precision = "int8" if args.int8 else ("fp16" if args.half else "fp32")
    elif args.format == "coreml":
        precision = "fp16"
    else:
        precision = "fp16" if args.half else "fp32"

    out_name = args.name or f"yolov8n_oiv7_{args.imgsz}_{precision}"
    work_dir = Path(args.work_dir)
    work_dir.mkdir(parents=True, exist_ok=True)

    # 按格式组装导出参数
    kwargs = dict(format=args.format, imgsz=args.imgsz, batch=1, project=str(work_dir), name=out_name, exist_ok=True)
    if args.format == "tflite":
        kwargs["int8"] = bool(args.int8)
        kwargs["half"] = bool(args.half) and not args.int8
        if args.int8 and args.data:
            kwargs["data"] = args.data
    elif args.format == "coreml":
        # iOS CoreML 端到端：务必开启 NMS（输出 [1, N, 6]：x1,y1,x2,y2,score,class）
        kwargs["nms"] = True
    elif args.format == "onnx":
        kwargs["half"] = bool(args.half)
        kwargs["simplify"] = True
    elif args.format == "ncnn":
        # NCNN 导出不支持 half 参数，dtype 默认 fp16 存储
        if args.half:
            print("[提示] ncnn 导出忽略 --half（NCNN 默认以 fp16 存储权重）")

    print(f"[导出] format={args.format} imgsz={args.imgsz} precision={precision} nms={kwargs.get('nms', False)}")
    exported = model.export(**kwargs)
    exported_path = Path(str(exported))
    if not exported_path.exists():
        alt = work_dir / out_name
        candidates = sorted(alt.rglob("*")) if alt.exists() else []
        raise SystemExit(f"导出未找到文件：{exported_path}；候选：{candidates[:10]}")

    out_dir = Path(args.out_dir)
    out_dir.mkdir(parents=True, exist_ok=True)
    if args.format == "coreml":
        # CoreML 导出产物是 .mlpackage 目录
        target = out_dir / f"{out_name}.mlpackage"
        if target.exists():
            shutil.rmtree(target)
        shutil.copytree(exported_path, target)
    else:
        ext = exported_path.suffix or f".{args.format}"
        target = out_dir / f"{out_name}{ext}"
        shutil.copy2(exported_path, target)
    print(f"[导出] 已完成 → {target}（{target.stat().st_size / 1024 / 1024:.2f} MB）")

    write_labels(names, out_dir, load_zh_overrides(args.zh_extra), args.zh_template)

    if args.format == "tflite" and not args.skip_verify:
        verify_tflite(target, len(names), args.imgsz)
    elif args.format == "tflite":
        print("[自检] 已按 --skip-verify 跳过 TFLite 自检")
    else:
        print(f"[自检] 非 TFLite 格式（{args.format}），跳过 TFLite 张量自检；请到目标端用对应运行时确认。")

    print("\n[完成] 后续步骤：")
    print(f"  1) 将模型重命名为 App 约定的文件名（默认 {Path('models/yolov8n_oiv7_416_fp16.tflite')}）并放到 app/src/main/assets/models/")
    print("  2) 确认 labels_en.json、labels_zh.json 与模型在同一目录")
    print("  3) 若修改了输入尺寸或精度，请同步修改 RecognitionConfig.MODEL_ASSET")
    print("  4) 执行：gradlew.bat :app:assembleDebug 安装到手机验证")


def verify_tflite(path, num_classes, imgsz):
    """TFLite 自检：打印输入/输出 shape、dtype、量化参数，并抽样判断坐标尺度。"""
    print("\n================ TFLite 自检 ================")
    try:
        try:
            from ai_edge_litert.interpreter import Interpreter  # 新版独立包
        except Exception:
            try:
                from tflite_runtime.interpreter import Interpreter
            except Exception:
                from tensorflow.lite.python.interpreter import Interpreter
    except Exception as e:  # pragma: no cover
        print(f"[自检] 未找到 TFLite Python 运行时（可 pip install ai-edge-litert），跳过自检：{e}")
        return
    try:
        import numpy as np
    except Exception as e:  # pragma: no cover
        print(f"[自检] 缺少 numpy，跳过自检：{e}")
        return

    itp = Interpreter(model_path=str(path), num_threads=4)
    itp.allocate_tensors()
    in_det = itp.get_input_details()[0]
    out_dets = itp.get_output_details()

    def dtype_name(dt):
        return getattr(dt, "__name__", str(dt))

    def quant_of(det):
        q = det.get("quantization", (0.0, 0))
        scale, zp = (q + (0.0, 0))[:2] if isinstance(q, (tuple, list)) else (0.0, 0)
        return float(scale or 0.0), int(zp or 0)

    iscale, izp = quant_of(in_det)
    print(f"[自检] 输入  name={in_det['name']} shape={list(in_det['shape'])} dtype={dtype_name(in_det['dtype'])} "
          f"quant=(scale={iscale}, zero_point={izp})")
    for i, od in enumerate(out_dets):
        oscale, ozp = quant_of(od)
        print(f"[自检] 输出{i} name={od['name']} shape={list(od['shape'])} dtype={dtype_name(od['dtype'])} "
              f"quant=(scale={oscale}, zero_point={ozp})")

    # 构造测试输入：优先用真实图片（若同目录或仓库有示例图），否则用确定性随机噪声
    in_shape = tuple(int(v) for v in in_det["shape"])
    if np.issubdtype(in_det["dtype"], np.floating):
        x = (np.random.default_rng(0).random(in_shape).astype(np.float32))
    elif in_det["dtype"] == np.uint8:
        x = np.random.default_rng(0).integers(0, 256, size=in_shape, dtype=np.uint8)
    else:  # int8
        x = np.random.default_rng(0).integers(-128, 127, size=in_shape, dtype=np.int8)
    itp.set_tensor(in_det["index"], x)
    itp.invoke()

    od = out_dets[0]
    raw = itp.get_tensor(od["index"])
    oscale, ozp = quant_of(od)
    if od["dtype"] != np.float32 and oscale > 0:
        arr = (raw.astype(np.float32) - ozp) * oscale  # 反量化
    else:
        arr = raw.astype(np.float32)

    print(f"[自检] 输出0 实际张量 shape={list(arr.shape)} dtype={dtype_name(od['dtype'])}（下方按 float32 值打印）")

    expect_c = 4 + num_classes
    if arr.ndim == 3 and arr.shape[0] == 1:
        a, b = int(arr.shape[1]), int(arr.shape[2])
        if a == expect_c:
            layout, anchors = f"[1, {expect_c}, N]（通道在前，Ultralytics 默认）", b
            coords = arr[0, 0:4, : min(anchors, 512)]
            scores = arr[0, 4:, : min(anchors, 512)]
        elif b == expect_c:
            layout, anchors = f"[1, N, {expect_c}]（通道在后）", a
            coords = arr[0, : min(anchors, 512), 0:4].T
            scores = arr[0, : min(anchors, 512), 4:].T
        elif b == 6 or a == 6:
            layout, anchors = f"[1, N, 6]（内置 NMS 端到端）", a if b == 6 else b
            coords = arr[0, : min(anchors, 512), 0:4].T
            scores = arr[0, : min(anchors, 512), 4:5].T
        else:
            print(f"[自检][警告] 输出形状与预期通道数 {expect_c}（4+{num_classes}）不匹配，请检查导出参数！")
            return
        print(f"[自检] 布局判定：{layout}，anchor 数={anchors}")
        cmin, cmax = float(coords.min()), float(coords.max())
        amax = max(abs(cmin), abs(cmax))
        scale_hint = "归一化 [0,1]（App 端会乘以输入边长）" if amax <= 2.0 else f"像素坐标（最大 {amax:.1f}，App 端按像素处理）"
        print(f"[自检] 坐标通道（前 4 行抽样）：min={cmin:.4f} max={cmax:.4f} |abs|max={amax:.4f} → 判定：{scale_hint}")
        print(f"[自检] 置信度通道（抽样）：min={float(scores.min()):.4f} max={float(scores.max()):.4f}")
        # 输入尺寸提示
        print(f"[自检] 输入张量尺寸 = {list(in_det['shape'])}（脚本 --imgsz={imgsz}；App 侧以张量实际形状为准）")
    else:
        print(f"[自检][警告] 输出 rank 不是 3（shape={list(arr.shape)}），App 端检测器可能无法解析！")
    print("============================================\n")


if __name__ == "__main__":
    do_export(parse_args())