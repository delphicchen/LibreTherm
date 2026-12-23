import pathlib, subprocess
W = pathlib.Path('/content/qat'); s = (W / 'setup.log').read_text().splitlines() if (W / 'setup.log').exists() else []; print('setup:', s[-1] if s else 'starting')
for l in sorted(W.glob('train_*.log')): print(l.stem[6:], '|', ' || '.join(l.read_text().splitlines()[-2:])[-330:])
print(subprocess.run(['nvidia-smi', '--query-gpu=utilization.gpu,memory.used', '--format=csv,noheader'], capture_output=True, text=True, timeout=10).stdout.strip())
