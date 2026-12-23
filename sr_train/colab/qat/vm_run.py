# On the VM: CIDIS (sparse clone), then the runs, three at a time. Detached by the launcher.
import subprocess, sys, pathlib, tarfile
W = pathlib.Path('/content/qat'); log = open(W / 'setup.log', 'a')
def sh(*c): subprocess.run(c, check=True, stdout=log, stderr=log)
try:
    tarfile.open(W / 'qat.tgz').extractall(W, filter='data')
    c = '/content/cidis'
    if not pathlib.Path(c).exists():
        sh('git', 'clone', '-q', '--depth', '1', '--filter=blob:none', '--sparse', 'https://github.com/vision-cidis/CIDIS-dataset.git', c)
        sh('git', '-C', c, 'sparse-checkout', 'set', 'dataset/thermal/train')
    print('SETUP DONE', file=log, flush=True)
    # 12-23 round 2: the smaller sizes; a8 = for the CPU, first and last conv in float
    runs = [('medium', 16), ('lite', 16), ('micro', 16), ('medium', 8), ('lite', 8), ('micro', 8)]
    for i in range(0, 6, 3):
        ps = [subprocess.Popen([sys.executable, str(W / 'train_qat.py'), '--pth', str(W / f'{m}.pth'), '--tag', f'{m}_a{b}', '--act', str(b), *(['--ends'] if b == 8 else []),
                                '--yml', str(W / 'burst.yml')], stdout=open(W / f'train_{m}_a{b}.log', 'w'), stderr=subprocess.STDOUT) for m, b in runs[i:i + 3]]
        for p in ps: p.wait()
    print('ALL DONE', file=log, flush=True)
except Exception as e:
    print('FAILED', repr(e), file=log, flush=True)
