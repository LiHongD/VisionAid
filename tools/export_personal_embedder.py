"""Export the offline MobileNetV3Small image embedding model for VisionAid."""

import argparse
from pathlib import Path
import sys


DEFAULT_OUTPUT = Path(__file__).resolve().parents[1] / "app/src/main/assets/models/personal_embedder.tflite"
SIZE = 224


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    weights = parser.add_mutually_exclusive_group(required=True)
    weights.add_argument("--weights", type=Path, help="Local official ImageNet no-top weights (.h5)")
    weights.add_argument("--download-imagenet", action="store_true", help="Allow Keras to download official weights if uncached")
    parser.add_argument("--output", type=Path, default=DEFAULT_OUTPUT)
    parser.add_argument("--int8", action="store_true", help="Quantize operations to INT8 and retain FLOAT32 input/output")
    parser.add_argument("--calibration-dir", type=Path, help="Local representative foreground crops for --int8")
    args = parser.parse_args()
    if args.int8 and not args.calibration_dir:
        parser.error("--int8 requires --calibration-dir")
    if args.weights and not args.weights.is_file():
        parser.error("--weights must point to an existing file")

    try:
        import numpy as np
        import tensorflow as tf
        from tensorflow.python.framework.convert_to_constants import convert_variables_to_constants_v2
    except ImportError as exc:
        sys.exit(f"Use a Python environment with TensorFlow and NumPy installed: {exc}")

    model = tf.keras.applications.MobileNetV3Small(
        include_top=False, pooling="avg", include_preprocessing=True,
        input_shape=(SIZE, SIZE, 3), weights="imagenet" if args.download_imagenet else None,
    )
    if args.weights:
        model.load_weights(str(args.weights))

    @tf.function(input_signature=[tf.TensorSpec([1, SIZE, SIZE, 3], tf.float32, name="rgb")])
    def embed(rgb):
        return model(rgb, training=False)

    frozen = convert_variables_to_constants_v2(embed.get_concrete_function())
    converter = tf.lite.TFLiteConverter.from_concrete_functions([frozen])
    converter.optimizations = [tf.lite.Optimize.DEFAULT]
    if args.int8:
        from PIL import Image

        images = sorted(p for p in args.calibration_dir.rglob("*") if p.suffix.lower() in {".jpg", ".jpeg", ".png"})
        if len(images) < 8:
            parser.error("provide at least eight representative calibration crops")

        def representative_data():
            for path in images[:200]:
                with Image.open(path) as image:
                    rgb = image.convert("RGB").resize((SIZE, SIZE), Image.Resampling.BILINEAR)
                    yield [np.asarray(rgb, dtype=np.float32)[None, ...]]

        converter.representative_dataset = representative_data
        converter.target_spec.supported_ops = [tf.lite.OpsSet.TFLITE_BUILTINS_INT8]
        converter.inference_input_type = tf.float32
        converter.inference_output_type = tf.float32
    else:
        converter.target_spec.supported_types = [tf.float16]
    model_bytes = converter.convert()
    verify(tf, np, model_bytes)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    temporary = args.output.with_suffix(".tflite.tmp")
    temporary.write_bytes(model_bytes)
    temporary.replace(args.output)
    print(f"Saved {args.output} ({len(model_bytes) / 1048576:.2f} MiB)")


def verify(tf, np, model_bytes):
    interpreter = tf.lite.Interpreter(model_content=model_bytes, num_threads=4)
    interpreter.allocate_tensors()
    source, = interpreter.get_input_details()
    target, = interpreter.get_output_details()
    assert tuple(source["shape"]) == (1, SIZE, SIZE, 3) and source["dtype"] == np.float32
    assert len(target["shape"]) == 2 and target["shape"][0] == 1 and target["dtype"] == np.float32
    print(f'Input {source["shape"]} {source["dtype"]} RGB [0,255]')
    print(f'Output {target["shape"]} {target["dtype"]}; dimensions {target["shape"][1]}')

    def predict(image):
        interpreter.set_tensor(source["index"], image)
        interpreter.invoke()
        vector = interpreter.get_tensor(target["index"])[0]
        norm = np.linalg.norm(vector)
        assert np.isfinite(norm) and norm > 0
        return vector / norm

    image = np.random.default_rng(76).integers(0, 256, (1, SIZE, SIZE, 3)).astype(np.float32)
    shifted = np.clip(np.roll(image, 13, axis=2) + 17.0, 0.0, 255.0).astype(np.float32)
    a, b = predict(image), predict(shifted)
    same, shifted_score = float(a @ a), float(a @ b)
    assert abs(same - 1.0) < 1e-4
    assert np.isfinite(shifted_score) and -1.0001 <= shifted_score <= 1.0001
    print(f"L2 cosine self={same:.6f}, shifted={shifted_score:.6f}")


if __name__ == "__main__":
    main()
