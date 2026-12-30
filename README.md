# Net Shot

Android app that watches a net session filmed from behind the bowler and calls each shot: where the ball would have gone, where it would land and how many runs, against a field you set. This version plays a saved video at normal speed, exactly as a live camera would feed it. Live camera comes next.

Scored videos are kept under Sessions. Tap a shot to replay it in slow motion with the ball's path. Keep the original video on the phone, because replays play from it.

## Run it
**On your Pixel (the only place the speed means anything)**
1. Turn on Developer options and USB debugging, plug the phone in and accept the prompt.
2. Double-click `run_on_phone.bat`. It builds the app, installs it, plays a 3-shot clip and prints the results.
3. `run_on_phone.bat full` does the whole 36-shot reel.

**On an emulator** (good for checking screens, not speed): in Android Studio open this folder, then Device Manager > Create device, start it, and run the same file. It needs several GB of disk.

**In Android Studio**: open this folder, let it finish syncing, choose the `fast` build variant for `app`, press Run.

Use the `fast` variant for any timing. The normal `debug` one is several times slower.

**On GitHub**: with `.github/workflows/build.yml` in place, every push builds the app, runs the maths tests and checks the clip on an emulator. The clip shows a real person, so keep the repository private.

## What's where
- `core` - the predictor, plain Kotlin with no Android in it. `Predictor.push()` takes one frame and its sound.
- `app` - screens, reading the video, timing.
- `desktop` - the same core on a computer (needs ffmpeg):
  `gradlew :desktop:run --args="video.mp4 --feet 1090"` where 1090 is the picture row of the batter's feet.
  Add `--mirror` to flip the picture and score it as a right-hander.
  `gradlew :desktop:selfTest` checks the maths against the Python version.
- `testdata` - the clip and the expected answers.

## Swapping in a trained ball finder
Write a class with the two functions in `BallFinder` (see `core/.../Finder.kt`): one gets the still background before a hit, the other returns likely ball positions in a frame. Add it to `Finders.all` in `app/.../Runner.kt`. A button then appears on the start screen to switch between them, and the shared results say which one was used.

## Limits
- Video must be upright, 60 frames a second, 1080p or 4K, with sound.
- The phone has to be where it was for the highlights reel: chest high, about 7 m from the batter, in the same net. Net width and camera height are typed into `Camera` in `Flight.kt`.
- The rules were tuned on the 36 shots in the reel and have not been tried on other footage.
- Direction on fast shots can move by 20 degrees or more from tiny picture differences.
