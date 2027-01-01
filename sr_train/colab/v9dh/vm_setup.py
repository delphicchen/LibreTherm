#!/usr/bin/env python3
"""v9 on a bare Colab VM (sr_train/PLAN_V9.md): the HR crops only (FLIR aligned + CIDIS train, as v8h's
vm_setup.py); train_v9.py needs no Real-ESRGAN. Logs to /content/v9/setup.log, last line SETUP DONE / FAILED."""
import pathlib, shutil, subprocess, sys, tarfile, traceback, zipfile

W = pathlib.Path('/content/v9'); R = W / 'sr_train'; LOG = W / 'setup.log'


def log(s):
    with open(LOG, 'a') as f: f.write(str(s).rstrip() + '\n')


def sh(cmd, cwd=None):
    r = subprocess.run(cmd, cwd=cwd, shell=isinstance(cmd, str), capture_output=True, text=True)
    log(f'$ {cmd if isinstance(cmd, str) else " ".join(map(str, cmd))}  -> {r.returncode}')
    if r.returncode:
        log(r.stdout[-3000:] + r.stderr[-3000:]); raise RuntimeError(f'failed: {cmd}')


def main():
    R.mkdir(exist_ok=True)
    with tarfile.open(W / 'sr_train.tgz') as t: t.extractall(R, filter='data')
    from huggingface_hub import hf_hub_download
    raw = pathlib.Path('/content/raw'); (raw / 'flir_aligned').mkdir(parents=True, exist_ok=True)
    zp = hf_hub_download('jsonhash/FLIR_aligned', 'aligned.zip', repo_type='dataset', local_dir='/content/hf')
    with zipfile.ZipFile(zp) as z:
        for n in z.namelist():
            if n.endswith('_PreviewData.jpeg'):
                with z.open(n) as src, open(raw / 'flir_aligned' / pathlib.Path(n).name, 'wb') as out: shutil.copyfileobj(src, out)
    pathlib.Path(zp).unlink(); log(f'flir: {len(list((raw / "flir_aligned").iterdir()))}')
    c = pathlib.Path('/content/cidis')
    if not (c / 'dataset/thermal/train').exists():
        sh(['git', 'clone', '-q', '--depth', '1', '--filter=blob:none', '--sparse', 'https://github.com/vision-cidis/CIDIS-dataset.git', str(c)])
        sh(['git', '-C', str(c), 'sparse-checkout', 'set', 'dataset/thermal/train', 'dataset/thermal/val'])
    if not (raw / 'cidis').exists(): shutil.copytree(c / 'dataset/thermal/train', raw / 'cidis')
    sh(f'{sys.executable} scripts/prepare_thermal_dataset.py --raw /content/raw --out /content/hr --meta /content/hr.txt --crop 480 --min-side 448 --stride 160', cwd=R)
    log(f'crops: {len(open("/content/hr.txt").read().split())}'); log('SETUP DONE')


try: main()
except Exception: log(traceback.format_exc()); log('SETUP FAILED')
