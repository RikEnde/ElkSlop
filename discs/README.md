# Discs

Disc images for the Plus 3, in ADFS format. Only one is in the repository; any
others you put or save here stay local (see `.gitignore`).

| File | What it is | Source |
|---|---|---|
| `welcome.adf` | The Plus 3 Welcome disc | `discs/WelcomeDisc.adf` in the Elkulator 1.0 Linux distribution, unchanged |

SHA-256 `055966a7...f426`.

## Using them

Discs need a Plus 3. Start with one in drive 0 and boot it:

```sh
./run.sh --model plus3 --disc discs/welcome.adf --boot
```

or choose **Machine > Restart As > Electron + Plus 3**, then **Disc > Drive 0 >
Insert Disc...** and press SHIFT+BREAK (Shift+F12).

ADFS ignores the disc when the machine is switched on or hard reset, as if F
were held down, so a disc boots only on a SHIFT+BREAK after the machine has
started. `--boot` waits two seconds and then presses it for you.

Before saving to a disc that wasn't booted, type `*MOUNT`; until then ADFS
answers "No directory". With the Plus 3 fitted, ADFS is the current filing
system, so type `*TAPE` to use the cassette (`--run` does this for you).

## Formats

- `.adf`: one side, 40 tracks (ADFS S, 160 KiB) or 80 tracks (ADFS M, 320 KiB).
- `.adl`: both sides of an 80-track disc (ADFS L, 640 KiB), the tracks of the
  two sides interleaved.

**Disc > Drive *n* > New Blank Disc** makes an empty, formatted ADFS M or L
disc, which lives only in memory until you choose **Save Disc As...**. From
then on, as for a disc inserted from a file, changes are written back to the
file when the drive motor stops, and when you eject the disc or quit. An image
file you can't write to is inserted write-protected.

## Copyright

The Welcome disc is © Acorn Computers Ltd. It isn't covered by Elkslop's BSD
licence, and no licence for it has been granted to this project; see
[LicenseRef-Acorn-ROM.txt](../LICENSES/LicenseRef-Acorn-ROM.txt).
