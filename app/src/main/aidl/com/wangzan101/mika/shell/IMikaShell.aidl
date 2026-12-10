// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.shell;

import android.app.PendingIntent;
import android.content.Intent;
import android.os.ParcelFileDescriptor;
import android.os.Bundle;
import android.os.IBinder;
import android.view.Surface;

// Resident service running in a process with the shell identity (uid 2000): the built-in helper started through Wireless debugging.
interface IMikaShell {
    int createDisplay(in Surface surface, int width, int height, int dpi) = 1;
    void releaseDisplay(int displayId) = 2;
    // 0=started 1=the user is using that app on the main screen (not started, the main screen is not disturbed) 2=no launchable entry point 3=error
    int startApp(int displayId, String packageName) = 3;
    int topTaskId(int displayId) = 4;
    boolean moveTask(int taskId, int displayId) = 5;
    boolean injectKey(int displayId, int keyCode) = 6;
    boolean injectTap(int displayId, int x, int y) = 7;
    boolean setAudioMuted(String packageName, boolean muted) = 8;
    // Cold start: kill the app's process first, then start it; return value as startApp; when the user is using it on the main screen it is not killed and 1 is returned;
    // when the app has tasks outside Mika's displays it is not killed, a normal start is done instead and 4 is returned
    int restartApp(int displayId, String packageName) = 9;
    // The package's current PLAY_AUDIO mode (allow/ignore/default...); null when it can't be read
    String getAudioMode(String packageName) = 10;
    // Set PLAY_AUDIO back to the given mode; used to restore it from the persisted record after Mika exits abnormally
    boolean setAudioMode(String packageName, String mode) = 11;
    // The display the task is on; -1 when the task no longer exists
    int displayOfTask(int taskId) = 12;
    // The package that the task's topmost page belongs to; null when the task does not exist
    String packageOfTask(int taskId) = 13;
    // Set the clipboard to this plain text as shell (without the system's "Copied" overlay), for pasting into editors that only accept real input.
    // The content is marked sensitive (API 33+). Records the original clipboard before the first set; leaves it alone when the original clipboard can't be read. Returns 0=set 1=original clipboard can't be read (unchanged) 2=error
    int setClipText(String text) = 14;
    // Restore the clipboard from before setClipText (clear it if it was empty); if the user has replaced it, leave it and treat it as done; if it can't be read right now, keep the record and return false to restore next time
    boolean restoreClip() = 15;
    // Open a link or an Android settings page (with an empty action, opens uri as VIEW; packageName restricts which app opens it).
    // Return value as startApp, plus 5=no app can open it 6=link not allowed; when the resolved app has a task on the main screen it is not started and 1 is returned
    int startView(int displayId, String action, String uri, String packageName) = 17;
    // The Mika virtual display holding this package's task (used to check conflicts between parallel tasks); -1 when it is not on any Mika display
    int displayOfPackage(String packageName) = 18;
    // Text of the user's clipboard before setClipText (empty string if it was empty or not text); null when nothing is waiting to be restored. Lets Mika keep an encrypted copy and restore it after its process is killed
    String savedClipText() = 19;
    // When the clipboard still holds ours, which Mika put there, switch back to the user's original text original (clear it for an empty string); leave it if the user has replaced it
    // Returns true when restored, replaced by the user, or no longer needing a restore; false when it can't be read right now or the write fails, and the caller keeps the encrypted copy
    boolean restoreClipText(String original, String ours) = 20;
    // [uid, pid] of the service's process; before accepting the built-in helper's Binder, Mika uses it to confirm the helper is in the very process that came to hand it over
    int[] identity() = 21;
    // Undo the changes this Mika binding left behind (restore the clipboard, unmute, release all virtual displays) without exiting the process; used when the built-in helper is unbound
    void releaseAll() = 22;
    // Connect as shell to the debug socket of Mika's own WebView (abstract name webview_devtools_remote_<pid>, pid must be a Mika process),
    // and hand the connected socket back; null when the name breaks the rules or it can't connect. Used when the system blocks Mika's own direct connection
    ParcelFileDescriptor openDevtoolsSocket(String name) = 23;
    // Run a command as shell in the context of the virtual display already built for this task; returns exitCode and output.
    Bundle runSystemCommand(int displayId, String command) = 24;
    // Full class name of the topmost Activity on the current virtual display; null when there is no task.
    String topActivity(int displayId) = 25;
    // Send Ctrl+key to this display (only A select-all and V paste are allowed): 0=key down not delivered 1=full key press delivered 2=maybe only partly delivered
    int injectCtrlKey(int displayId, int keyCode) = 26;
    // Raw output of `pm list users`; null on error
    String listUsers() = 27;
    // Raw output of `pm list packages --user <userId>`; null on error
    String listPackages(int userId) = 28;
    // Whether the package ships with the system (including updated system apps); false when it can't be looked up
    boolean isSystemPackage(String packageName) = 29;
    // Share a piece of text to the package (ACTION_SEND text/plain, EXTRA_TEXT), started on this display; return value as startApp, plus 5=the package has no page that receives text shares;
    // when the package has a task on the main screen it is not started and 1 is returned
    int startShare(int displayId, String packageName, String text) = 30;
    // Watch the main screen for windowMs from now: every task that comes to the top of the main screen during that time is recorded (see mainArrivals); returns the task on top of the main screen right now, -1 if none.
    // The agent calls it before each action: when an app opens another app from the background rather than from its own page on Mika's display, the system puts it on the main screen, and Mika uses this to recognize it and move it back
    int watchMainScreen(int windowMs) = 31;
    // Tasks that came to the top of the main screen after sinceUptimeMs (SystemClock.uptimeMillis), in order; for the fields see MainScreenWatch.toBundle. null on error
    Bundle mainArrivals(long sinceUptimeMs) = 32;
    // The user the task belongs to (app clones and work profiles are other users); -1 when the task does not exist
    int userOfTask(int taskId) = 33;
    // One single-finger touch stroke on Mika's own display: at times[i] ms (relative to the down) the finger is at (xs[i], ys[i]); the first point is the down, the last point is the up.
    // Injects them one by one on schedule and returns only when done (at most about 10 seconds); false when it is not Mika's display, the arguments are wrong, or the down was not injected
    boolean injectStroke(int displayId, in int[] xs, in int[] ys, in long[] times) = 34;
    // System actions (set an alarm, a timer, open the alarm list, open a prefilled new calendar event, see SystemIntents; no other intent is ever started), started on this display.
    // Starts as shell first; when the receiving page requires a permission that Mika has (such as setting alarms) and shell lacks, sends instead the asMika that Mika prepared (started as Mika,
    // still on this display). Return value as startView: 5=no page receives it, 6=not on the allow list; when the receiving app has a task on the main screen it is not started and 1 is returned
    int startSystemAction(int displayId, in Intent intent, in PendingIntent asMika) = 35;
    // Run a setup command as shell (granting permissions, the accessibility service list and so on; the same as running it through paired Wireless debugging), not tied to any display; returns exitCode and output.
    // When the helper was started by a computer over USB and Wireless debugging was never paired, Mika's commands of this kind can only go through here
    Bundle runCommand(String command) = 36;
    // Whether the helper should bring Mika back up after Mika's process is killed (RestoreWish.flags: 1=bring it up 2=write the accessibility service back before bringing it up).
    // The helper can't read Mika's settings and only keeps the last one handed to it; Mika hands it over after every handover and whenever the wish changes
    void setRestoreWish(int flags) = 37;
    // The other users whose apps can be opened (app clones, work profiles and the like; rules in AppCopies): users=int[] IDs, summary=one line for diagnostics
    // (ID, flags, type, profile group; no names and nothing about what is installed); null when the users can't be read
    Bundle appCopyUsers() = 38;
    // Open the package in another user userId, started on this display; only accepts the users listed by appCopyUsers, returns 8 for others. Return value as startApp / restartApp.
    // Occupancy on the main screen or on Mika's other displays is checked only for this copy (package name + user): the user using the original copy on the main screen does not block this copy, and vice versa.
    // With cold, only the process in this user is killed and the other copy is left alone; when userId is Mika's own user it is the same as startApp / restartApp
    int startAppInUser(int displayId, String packageName, int userId, boolean cold) = 39;
    // The Mika virtual display holding the package's task in user userId; -1 when it is not on any Mika display
    int displayOfPackageInUser(String packageName, int userId) = 40;

    // Main-screen device preparation, kept apart from the virtual display key allow list; credentials are passed only through Binder, never on the shell command line.
    boolean wakeDevice() = 41;
    boolean dismissDeviceKeyguard() = 42;
    // clear=number of existing characters to delete before typing (0 for an empty field, so that a DEL on an empty field doesn't close the password page on some systems)
    boolean enterDeviceCredential(int kind, in byte[] credential, int clear) = 43;

    // Same as getAudioMode / setAudioMuted / setAudioMode, acting on the copy in user userId (app clone, work profile);
    // when userId is Mika's own user it is the same as the original ones. PLAY_AUDIO is set per package + user, so the two copies do not affect each other
    String getAudioModeInUser(String packageName, int userId) = 44;
    boolean setAudioMutedInUser(String packageName, int userId, boolean muted) = 45;
    boolean setAudioModeInUser(String packageName, int userId, String mode) = 46;
    // The package (the copy in userId) has a visible task on the main screen, i.e. the user is using it on the main screen; true when the main screen can't be read clearly
    boolean visibleOnMainScreen(String packageName, int userId) = 47;

    // Task finished: handle the apps on this display by the rules (see AppsAfterTask), then release the display. Apps that are kept move to the main screen at the very back (not in front of the user),
    // the ones making sound and the ones in close are closed with the display. keep / close are keys marked by the model (package name; for another copy package@user).
    // Returns AppsAfterTask.KEY_*: kept=keys kept, closed="key:reason" of those closed, note=a one-line reason when they couldn't be moved (may be empty). null when it is not Mika's display
    Bundle finishDisplay(int displayId, in String[] keep, in String[] close) = 48;
    // When the secure lock screen is still on the notification/fingerprint page, do one generic swipe up targeted at SystemUI; no credentials involved.
    boolean revealDeviceCredential() = 49;

    // Type printable ASCII as key events, only on Mika's virtual display and in the given topmost task; no control characters are sent
    // 0=not sent 1=all events delivered 2=delivery uncertain (maybe only a prefix was typed)
    int injectAsciiText(int displayId, int taskId, String packageName, String text) = 50;

    // One targeted tap at SystemUI, for fallback buttons such as "Use password" on biometric-first lock screens; no credentials involved.
    boolean revealDeviceCredentialTap(int x, int y) = 51;

    // Call audio is separate from call control. 0=auto, 1=direct carrier audio, 2=Android PSTN redirect.
    Bundle probeCallAudio(int mode) = 52;
    // ACTIVE carrier calls only; owner is separate for each call, and it stops when the owner dies. The anonymous pipes, readable downlink and writable uplink, are both mono PCM16LE.
    Bundle openCallAudio(int mode, IBinder owner) = 53;
    void stopCallAudio(IBinder owner) = 54;
    boolean flushCallAudio(IBinder owner) = 55;
    Bundle callAudioStats(IBinder owner) = 56;

    // Absolute path under the current user's /sdcard or /storage/emulated/<user>, sorted by name; afterName=null the first time, limit is 1..128.
    // status=ok/not_found/denied/not_directory/invalid/io_error; on success names and types
    // (0=other or link 1=regular file 2=directory) have equal length, and a non-empty next is passed for the next page; no snapshot is guaranteed when the directory changes.
    Bundle listFiles(String path, String afterName, int limit) = 57;
    // Open a regular file read-only; result status=ok/not_found/denied/not_file/invalid/io_error,
    // on success fd is a ParcelFileDescriptor that the caller must close. The path is accessed with shell's permissions.
    Bundle openFile(String path) = 58;
    // Read-only, bounded search; returns status, paths, visited, truncated and an optional reason.
    Bundle searchFiles(String path, String name, String extension, long modifiedAfter, long modifiedBefore, int maxDepth, int maxEntries, int timeoutMs) = 59;
    // Replace the device-file bridge policy. Empty roots deny all access; protocol and revision are separate.
    Bundle setDeviceFilePolicy(int protocol, String session, long revision, in String[] roots, in boolean[] recursive) = 60;

    // Share a file from the workspace to a package: ACTION_SEND + EXTRA_STREAM, with read access granted on the content URI; only opens the share page, does not send.
    int startShareFile(int displayId, String packageName, String uri, String mime, String text) = 61;

    // Resize a Mika virtual display in place and replace the Surface that receives its frames, keeping the tasks on the display.
    boolean resizeDisplay(int displayId, in Surface surface, int width, int height, int dpi) = 62;

    // Find a task of the same app copy, preferring the given display, then the main screen, then other displays. Returns [taskId, displayId], empty when there is no task, null when reading fails.
    @nullable int[] findTaskForPackage(String packageName, int userId, int displayId) = 63;

    // Read the clipboard text right now as shell (shell has the permission to read the clipboard in the background); null when empty or unreadable
    @nullable String readClipText() = 64;

    // Record the sound the system is playing for seconds seconds, writing WAV into the returned pipe; info holds source (playback_capture / submix). null when it can't be started.
    @nullable ParcelFileDescriptor recordSystemAudio(int seconds, out Bundle info) = 65;

    // When this service runs as root (uid 0) (Shizuku's root mode): start a built-in helper, which drops to the shell identity and hands over through the provider just like one started via Wireless debugging;
    // nonce is passed through the new process's standard input, never on the command line. false when not root or it can't be started
    boolean startShellHelper(String apkPath, String packageName, int appUid, String certPin, String nonce) = 66;

    // Inject single- or multi-finger touch events as a live stream, only to Mika's own displays; up and cancel wait until they are handled.
    boolean injectTouchEvent(int displayId, int action, long downTime, long eventTime, in int[] pointerIds, in float[] xs, in float[] ys) = 67;

    // Result of the latest key injection (injectKey, injectCtrlKey, injectAsciiText and so on), values as in core's KeyInjection:
    // 0=not injected yet 1=delivered 2=refused by the system for lacking INJECT_EVENTS 3=not injected yet, but the helper lacks INJECT_EVENTS
    int keyInjectState() = 68;

    // Among the apps in keys (muted keys: package name for the original copy, package@user for another copy) and the apps on Mika's display displayId, the keys really making sound right now:
    // playing and not silenced for any reason (those blocked by PLAY_AUDIO are not counted). null when the system does not report player mute reasons (before Android 14) or they can't be read
    @nullable String[] audibleApps(int displayId, in String[] keys) = 69;

    // Second path when PLAY_AUDIO can't block it: apply a mute volume curve to the players this app copy (the one in userId) is playing right now; true when applied to at least one.
    // Removed as well when this app copy's PLAY_AUDIO is restored
    boolean silencePlayers(String packageName, int userId) = 70;

    // Keeps the destroy transaction number set earlier; AIDL requires either all methods to be numbered or none
    void destroy() = 16777114;
}
