"""Append publishing notices to the local, converted SpeechNotes model ZIP."""
from pathlib import Path
from shutil import copyfile
from zipfile import ZipFile, ZIP_DEFLATED

root = Path(__file__).resolve().parent
output = root.parents[1] / 'app/build/outputs'
archive = output / 'SpeechNotes-Translate-INT8-v1.zip'
copyfile(output / 'Wren-340M-INT8.zip', archive)
with ZipFile(archive, 'a', ZIP_DEFLATED) as package:
    for name in ['config.json', 'model.bin', 'shared_vocabulary.json', 'merges.bin']:
        package.getinfo('wren/' + name).comment = b'Modified by SpeechNotes. See wren/NOTICE.txt.'
    for name in ['NOTICE.txt', 'Gemma-Terms.md']:
        package.write(root / 'notices' / name, 'wren/' + name)
print(archive, archive.stat().st_size)
