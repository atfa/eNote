"""Fetch pinned SDK artifacts, validate their hashes, and extract compile/dex jars."""
from hashlib import sha256
from pathlib import Path
from subprocess import run
from sys import argv
from tempfile import NamedTemporaryFile
from zipfile import ZipFile

maven = 'https://repo.maven.apache.org/maven2/dev/rikka/shizuku'
version = '13.1.5'
artifacts = {
    'api': '4def9bde498ef8626614c2fc5db9af4749c86f16f6c33e3f5658d35e70bab59b',
    'provider': 'b0f18cd9812464ec171c53cac93a819fe411718a3965c311f01eb4de265381b3',
    'aidl': '33fe7191cdd69fcb66d649264f3b0c47acb2f3d6343afc05b98dbbff6f221963',
    'shared': '4659642c9339be0a26e9c65bb8648f7ad6d8f4a465f557993ccbc78802381635',
}
cache, output = map(Path, argv[1:])
cache.mkdir(parents=True, exist_ok=True)
output.mkdir(parents=True, exist_ok=True)


def obtain(name, url, digest):
    artifact = cache / name
    if not artifact.exists():
        with NamedTemporaryFile(dir=cache) as temp:
            run(['curl', '-fsSL', '--retry', '2', '--max-time', '30', url, '-o', temp.name], check=True)
            data = Path(temp.name).read_bytes()
            if sha256(data).hexdigest() != digest:
                raise SystemExit(f'Unexpected SHA-256: {name}')
            artifact.write_bytes(data)
    data = artifact.read_bytes()
    if sha256(data).hexdigest() != digest:
        raise SystemExit(f'Unexpected cached SHA-256: {artifact}')
    return artifact


for part, digest in artifacts.items():
    name = f'{part}-{version}.aar'
    with ZipFile(obtain(name, f'{maven}/{part}/{version}/{name}', digest)) as archive:
        (output / f'{part}.jar').write_bytes(archive.read('classes.jar'))
annotation = obtain('annotation-1.3.0.jar',
                    'https://dl.google.com/dl/android/maven2/androidx/annotation/annotation/1.3.0/annotation-1.3.0.jar',
                    '97dc45afefe3a1e421da42b8b6e9f90491477c45fc6178203e3a5e8a05ee8553')
(output / 'annotation.jar').write_bytes(annotation.read_bytes())
