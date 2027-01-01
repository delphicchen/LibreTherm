# v9 status on the VM, one short exec: the setup's last line, per run the newest log lines, then the GPU
import pathlib, subprocess
W = pathlib.Path('/content/v9'); f = W / 'setup.log'
over = (W / 'ended').exists()
print('setup:', f.read_text().splitlines()[-1] if f.exists() else 'no log')
for d in sorted((W / 'runs').glob('*')):
    q = d / 'log.txt'; lines = q.read_text().splitlines() if q.exists() else []
    it = [l for l in lines if l.startswith('iter')][-1:]; k = [i for i, l in enumerate(lines) if l.startswith('eval')][-1:]; ev = lines[k[0]:k[0] + 24] if k else []
    print(d.name, '|', *(it or ['-']), '|', 'DONE' if over or lines and lines[-1].startswith(('TRAIN DONE', 'DIVERGED')) else '', '\n    '.join([''] + [l for l in ev if not l.startswith('iter')]))
    if not lines and (d / 'out.log').exists(): print('   ', (d / 'out.log').read_text()[-400:])
try: print(subprocess.run(['nvidia-smi', '--query-gpu=utilization.gpu,memory.used,memory.total', '--format=csv,noheader'], capture_output=True, text=True, timeout=10).stdout.strip())
except Exception as e: print('gpu ?', type(e).__name__)
