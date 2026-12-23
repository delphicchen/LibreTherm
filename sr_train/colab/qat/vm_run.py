# On the VM: CIDIS (sparse clone), then the four runs, two at a time. Detached by the launcher.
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
    runs = [('c3', 16), ('t64', 16), ('c3', 8), ('t64', 8)]
    for i in range(0, 4, 2):
        ps = [subprocess.Popen([sys.executable, str(W / 'train_qat.py'), '--pth', str(W / f'{m}.pth'), '--tag', f'{m}_a{b}', '--act', str(b),
                                '--yml', str(W / 'v8c.yml')], stdout=open(W / f'train_{m}_a{b}.log', 'w'), stderr=subprocess.STDOUT) for m, b in runs[i:i + 2]]
        for p in ps: p.wait()
    print('ALL DONE', file=log, flush=True)
except Exception as e:
    print('FAILED', repr(e), file=log, flush=True)
