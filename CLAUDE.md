# BatSim: handoff notes

Android app for Firasat. One fixed phone behind the bowler films a net session. For each shot it tracks the ball, estimates where it would have gone on an open ground, and calls the runs against a set field. Tennis-ball cricket; the test reel is a left-handed batter. It does not need to be perfect. The aim is live results on his Pixel 11 Pro; he also has a spare Pixel 6a for testing.

README.md covers how to run things and what each module is. This file covers where the work stands (30 December 2026).

## State
- `core` (Kotlin) finds all 36 shots in the test reel with no extras. Computer timing: about 0.4 s from hit to answer, about 0.9 s at worst.
- `:desktop:selfTest` passes: 36 flight fits and 400 random shots match the Python version.
- The Android app builds on his laptop with no code changes (JDK 17, `gradlew.bat :app:assembleFast`) and runs on the Pixel 6a (Android 17). It plays saved video only; there is no live camera yet. Not tried on the Pixel 11 Pro.
- Pixel 6a, full reel, two runs on 30 December: 36 shots, 0 extra. Hit to answer 0.39 s typical, 0.89 s longest. Work per frame 8.7 ms typical, busy 56%, most it fell behind 0.42 s. No overheating, but each run was under 2 minutes.
- Pixel 6a, short clip, two runs: 3 shots, 0.44 to 0.50 s typical, 0.80 s longest.
- On the standard field the 6a gave the same run calls and directions as the desktop checker on all 36 shots.
- Version 0.2 of the app opens with a welcome page, asks for the batter's hand and height, and has a camera check (`CameraCheck.kt`) and a gate for videos with no batter in the right place (`VideoCheck` in `People.kt`). Pose detection is Google ML Kit, on the phone. There is no login: it would need a server.
- Version 0.5 (30 December) renames the app from Net Shot to BatSim (CricSim was taken on both stores), works out the batter's hand and animates field changes. The app ID (`com.mfirasat.netshot`), the settings file name and the laptop folder still say netshot. Changing the ID makes phones treat it as a new app without the saved sessions, and it can't change once the app is on the Play Store.
- Version 0.4 (30 December) adds position names, fielding rules, ready-made fields and spoken moves on the field page.
- Version 0.3 (30 December) adds the home page with the last session, a shot map with tappable shots, a slow-motion replay with the ball path (`Replay.kt`) and saved sessions (`Sessions.kt`, small JSON files in the app's own folder). Sessions link to the original video and don't copy it, so moving or deleting the video loses the replay but not the scores. Runs started with `run_on_phone.bat` are not saved.
- Version 0.3 on the 6a: full reel through the video picker, 36 shots, no crashes. Also tried: restart, stopping early, deleting, a missing video, large text. The replay's path starts at bat contact as it should; whether it sits exactly on the ball was not confirmed. Timing was not measured again.
- "Sure", "Likely" and "Shaky" come from how many re-runs give the same call (80% and 60%). That is not checked accuracy.
- Right-handers: the search zone and leg side are flipped. The reel mirrored (`--mirror` on the desktop checker) gives the same 36 calls, directions within 0.3 degrees.
- Right-hander test, 30 December, build 0.5 on the 6a: 94 balls cut from 4 of his videos, judged by eye (Claude Opus 5.6, from stills) before the app ran. 55 hits: 47 found, 8 missed. 33 misses or leaves: 15 wrongly scored. 6 can't tell. Right side of the wicket on 45 of the 47; within 30 degrees of the by-eye direction on 24 (middle gap 29, and the by-eye direction is itself rough). Answers 0.47 s typical, 0.87 s longest. The camera position was measured per clip for the app, so real use, where the phone slips, should be worse.
- Why it went wrong there: 5 of the 8 misses were too quiet for `Ear`; one was blocked by a false alarm just before it (3-second rest). 13 of the 15 wrongly scored balls were called on a sound after the ball had passed him. (Fixed after that run, see the next point.)
- False-alarm fix, 30 December (`Bowled.kt`): the app now watches for each ball being bowled and ignores sounds more than 53 frames (0.9 s) after it. Rule worked out on 3 of the 4 right-hander videos and the reel; the 4th was kept back. Laptop: wrongly scored balls 15 to 2 of 33 (5 to 1 of 12 on the kept-back video), hits 47 to 48 of 55, all 36 reel answers unchanged. The Pixel 6a gave the same totals on both videos: 0.43 s typical and 0.73 s longest on the right-hander, 0.39 and 0.80 s on the reel, busy 57 to 59%. All from one net. It can't catch a sound made just as the ball passes the bat, and a very slow lob over 0.9 s would be ignored.
- `gradlew :app:assembleFast -Pshare` makes a 16 MB app file for sending (64-bit phones only). The 0.6 one was installed on the Pixel 6a and gave the usual 36 shots on the reel, matching the laptop. 0.6 was not run on the right-hander video on the phone; the scoring is unchanged from the build that was.
- Direction, 30 December (0.6): on the right-hander videos the by-eye directions in `truth_*.txt` are NOT a fair reference. They assumed straight side nets, but the cage is 1.7 m either side at the back and 1.15 m at the front, so most off-side calls came out too straight. The ball's size in flight and in the net backs the app instead. Use those files for hit or miss and side only.
- What makes direction unreliable is having 4 points of path (very fast shots): starting the video 1 or 3 frames later moved 10 of 20 of those by over 15 degrees (or lost them), against 6 of 108 with 5 points or more. The app now always calls 4-point shots "Shaky". `rh/wob.py` and `SHIFT=1 rh/par.py` measure this.
- Tried and dropped: a tapered or even net, true camera angles for the reel, no net at all (all score the same, about 20 degrees from the ball-size direction, which is about as fine as that check goes); penalising paths whose ball width jumps (much worse). Dropping a first point over 1.5 times too wide (bat still on the ball) helped slightly but changes the fits the self test compares with Python, so it was left out.
- A second phone filming side-on would give true directions to check against. Nothing in the present footage can.
- Desktop checker: `--part a-b` runs only those frames, `--seek` jumps there (only for cleanly joined videos), `--points` prints tracks and bowled balls, `--spots` saves everything ball-like. `rh/par.py left|right out.txt` runs 8 parts at once (under a minute for the reel). Parts must start on a multiple of 6 frames or answers change.
- One frame's difference in where the 6-frame cycle starts moved one reel shot from 109 to -52 degrees, so direction is fragile even on the same video.
- That test's files are in `D:\nets\shot-predictor\rh`, outside the repository: `rh_all.mp4` (joined video, table in `rh_all.mp4.csv`), `truth_abc.txt` and `truth_d.txt` (by-eye calls; don't edit to suit the app), `compare.py`, `results_phone.csv`. Run the desktop checker on it with `--reel rh_all.mp4.csv --right`.
- The camera check has never been tried on a real batter. Its 6.3 to 8.0 m limits are a guess around the reel's 7 m, and the spot it saves (`cam_*` settings) is not used for scoring yet.
- GitHub Actions runs (`.github/workflows/build.yml`) sat in "Waiting for a runner" on 30 December and never started. Cause unknown.
- `D:\nets\shot-predictor` on his Windows laptop holds this project (`NetShot`), the full reel (`reel1080.mp4`) and the original Python (`code`).

## Next steps
1. Run both clips on the Pixel 11 Pro (`run_on_phone.bat`, then `run_on_phone.bat full`) and record the timing.
2. Test on a full uncut net session (misses, edges, dead time). None is available yet. Count missed shots, false alarms and wrong paths.
3. Only then decide on a trained ball finder. `BallFinder` in `core/.../Finder.kt` is the slot for it. The only labels so far come from the rules themselves, so training now would mostly copy them.
4. Live camera at 60 fps, with a setup screen using known points on the net.

## Things to know
- The rules were tuned on the same 36 shots they are tested on. Expect worse on new footage.
- Direction is the weak spot. On fast shots it can move 20 degrees or more from tiny pixel differences, even with the ball tracked correctly. Better calibration or a second angle would probably help more than a better ball finder.
- The short clip and the full reel give different directions for the same shots (shot 1: -64 and -85 degrees; shot 2: 57 and 75). Compare each file only with itself.
- The keeper and bowler cannot be moved on the field page (`Fielder.fixed`), and an older saved field gets them put back to standard.
- Fielders are named from where they stand (`Positions.kt`), never twice; if a spot is crowded the extra one is numbered ("Cover 2"). Names have no effect on scoring. Slips are counted out from the keeper.
- Fielding rules are in `Rules.kt`, from clause 28 of the ICC playing conditions: at most 2 behind square on the leg side (all formats), 5 on the leg side, 5 outside the 30-yard circle (2 in the powerplay), nobody on the pitch. A drag or spoken move that breaks one is undone. The ICC pages read were dated 2017 and Lord's page couldn't be read.
- Ready-made fields are in `Plans.kt`. The spin ones follow crictoday.com; the pace ones are common practice, not from a source. He hasn't checked any of them.
- The boundary is 55 m from the middle of the pitch (`Field.middle`), as in the real game. Before 0.4 it was measured from the batter, as in the Python version, so the self test compares with Python on that old layout.
- Voice (`Voice.kt`, `Spoken.kt`) uses Android's on-device speech recogniser and plain word matching, one sentence per tap. He chose to leave a language model out for now.
- The app works out the batter's hand from 20 moments in the video (`VideoCheck.look`): from behind the bowler a left-hander's toes point to the right of the picture. One picture is right about 4 times in 5, so it votes, and says it can't tell when the vote is weak. The setup page lets you change it, and Start scoring saves the hand as the batter's. Checked on 3 parts of the reel, the same 3 mirrored, and one video of his with a real right-hander (`PXL_20261222_151842089.mp4`): all right. The mirrored short clip came out as "can't tell". Videos named `reel1080*` skip all this and are always left-handed.
- When the field changes, fielders walk to their new spots and new names pop in gold (`FieldView.walkTo`). `Field.walkedFrom` picks who goes where, so the order of fielders in a field can differ; compare fields as sets.
- Field page tests: start the app with `--ez trial true` (standard field, saves nothing) and `--es speech file.pcm` (a 16 kHz mono 16-bit recording in the app's folder, used in place of the microphone).
- Run calls depend on the field saved in the app, and `result.txt` lists it. Choose Standard field before comparing run calls with the desktop or Python. Moved fielders changed 5 calls on the second 6a run. Test runs started with `run_on_phone.bat` always use the standard field and a left-hander.
- Speeds may read up to about 20% high: gravity measured from the ball's own flight came out at 12.1, not 9.8.
- Nothing has been checked against real landing spots.
- Camera height, lens, distance to the batter and net width are typed in for this one net (`Camera` in `Flight.kt`).
- The reel is 36 clips joined together. `reel_setup.csv` gives the joins and the camera position for each; the app uses it when the file name starts with `reel1080`.
- After changing `core`, run the self test, then the desktop checker on the full reel with `--reel testdata/reel_setup.csv --check testdata/expected.csv`. The normal result is 28 of 36 matching and 0 extra. The other 8 are the same ball with a different fit, so that check exits with an error even when all is well.
- The desktop checker needs `ffmpeg` on the PATH, and his laptop does not have it there. A copy sits in the Python 3.11 `imageio_ffmpeg` package; copy it to a temporary folder as `ffmpeg.exe` and add that folder to the PATH.
- Time only the `fast` build variant; `debug` is several times slower.
- The test clip shows a real person. Keep the repository private.

## How he likes to work
Casual and direct. Tell him plainly when something is wrong or untested.
