#!/usr/bin/env python3
"""The int16 input/output scales of the app's *_a16w8.tflite → npu/a16w8.json (LiteRtSr / LiteRtAlign read it).
  litert venv: python scripts/a16w8_scales.py ../android2/app/src/main/assets/npu"""
import glob, json, os, sys
from ai_edge_litert.interpreter import Interpreter
out = {}
for f in sorted(glob.glob(os.path.join(sys.argv[1], '*_a16w8.tflite')) + glob.glob(os.path.join(sys.argv[1], '*_a16w8.npu'))):
    r = Interpreter(model_path=f).get_signature_runner('serving_default'); m = {}
    for d in (r.get_input_details(), r.get_output_details()):
        for n, t in d.items():
            assert t['dtype'].__name__ == 'int16' and t['quantization'][1] == 0, (f, n)
            m[n] = float(t['quantization'][0])
    out[os.path.basename(f).rsplit('_a16w8', 1)[0]] = m
json.dump(out, open(os.path.join(sys.argv[1], 'a16w8.json'), 'w'), indent=1)
