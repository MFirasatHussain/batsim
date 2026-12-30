# Net Shot: handoff notes

Android app for Firasat. One fixed phone behind the bowler films a net session. For each shot it tracks the ball, estimates where it would have gone on an open ground, and calls the runs against a set field. Tennis-ball cricket, left-handed batter. It does not need to be perfect. The aim is live results on his Pixel 11 Pro; he also has a spare Pixel 6a for testing.

README.md covers how to run things and what each module is. This file covers where the work stands (30 December 2026).

## State
- `core` (Kotlin) finds all 36 shots in the test reel with no extras. Computer timing: about 0.4 s from hit to answer, about 0.9 s at worst.
- `:desktop:selfTest` passes: 36 flight fits and 400 random shots match the Python version.
- **The Android app has never been through a real Gradle build or run on any device.** It was only compiled against hand-made stand-ins for the Android classes. Expect the first build to need small fixes.
- GitHub Actions runs (`.github/workflows/build.yml`) sat in "Waiting for a runner" on 30 December and never started. Cause unknown.
- `D:\nets\shot-predictor` on his Windows laptop holds this project (`NetShot`), the full reel (`reel1080.mp4`) and the original Python (`code`).

## Next steps
1. Get a real build: `gradlew.bat :app:assembleFast`. Needs the Android SDK and a JDK (Android Studio has both). Fix whatever breaks.
2. Run `run_on_phone.bat` with the Pixel 6a on USB, then `run_on_phone.bat full`. The short clip should give 3 shots, the reel 36. Record the timing it prints.
3. Same on the Pixel 11 Pro.
4. Test on a full uncut net session (misses, edges, dead time). None is available yet. Count missed shots, false alarms and wrong paths.
5. Only then decide on a trained ball finder. `BallFinder` in `core/.../Finder.kt` is the slot for it. The only labels so far come from the rules themselves, so training now would mostly copy them.
6. Live camera at 60 fps, with a setup screen using known points on the net.

## Things to know
- The rules were tuned on the same 36 shots they are tested on. Expect worse on new footage.
- Direction is the weak spot. On fast shots it can move 20 degrees or more from tiny pixel differences, even with the ball tracked correctly. Better calibration or a second angle would probably help more than a better ball finder.
- Speeds may read up to about 20% high: gravity measured from the ball's own flight came out at 12.1, not 9.8.
- Nothing has been checked against real landing spots.
- Camera height, lens, distance to the batter and net width are typed in for this one net (`Camera` in `Flight.kt`).
- The reel is 36 clips joined together. `reel_setup.csv` gives the joins and the camera position for each; the app uses it when the file name starts with `reel1080`.
- After changing `core`, run the self test, then the desktop checker on the full reel with `--reel testdata/reel_setup.csv --check testdata/expected.csv`. The normal result is 28 of 36 matching and 0 extra. The other 8 are the same ball with a different fit, so that check exits with an error even when all is well.
- Time only the `fast` build variant; `debug` is several times slower.
- The test clip shows a real person. Keep the repository private.

## How he likes to work
Casual and direct. Tell him plainly when something is wrong or untested.
