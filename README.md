# Soft Motion (working name)

**An unofficial fork of [AbsentMotion](https://github.com/Comett1225/AbsentMotion) 5.7.1.** It is a separate app with its own name, icon and
package id. It is not made, endorsed or supported by the AbsentMotion authors, and it has no connection with Alight Motion or its makers.
Those names are used here only to say what the fork is based on and which project files it can open.

It is an early test version of a video and motion graphics editor, for Android phones and for Windows. The interface is AbsentMotion's.
What this fork changes:

- **Heavy effects play smoothly on weak phones:** effects are drawn at the size of the preview, heavy frames are prepared in the background,
  and videos get light 480p copies. Export is not affected.
- **Effects of its own:** Schizomax, Breakcore, Strobe, Fire Aura, Neon Aura, Live Outline and Blob Tracking (`tools/fork_effects/`).
- **Beats:** the beats of the music are marked by themselves when an effect that follows them is added.
- **Drawing:** frame by frame, with an onion skin.
- **Cutout by touch:** tap what should stay.
- **Taken by hand from AbsentMotion 6.0 to 6.1.1:** cuts that keep playing the first time, beat marks from a model, a point tracker that finds its
  target again, faster exports with Motion Blur (the look of 5.7 is kept), H.265 on the graphics card without Microsoft's extension, less memory
  on Android, and AI apps that change projects over MCP (by [krutkrutaya](https://github.com/krutkrutaya)). Thanks also to
  [Hada45](https://github.com/Hada45) and [Mandrusian](https://github.com/Mandrusian), whose work is part of these versions. New in this fork: the AI app's changes show at once in the open editor and can be undone there.
- **An FPS counter and a work log** in the settings, to see what slows the preview down.

## Problems and questions

Please report problems with Soft Motion here, not to the AbsentMotion authors: they did not make this version and cannot help with it.
For the original editor, its guide and its community, go to the [AbsentMotion repository](https://github.com/Comett1225/AbsentMotion).

## Test builds

Builds are on the Releases page. They are signed with a test key that is part of this repository, so anyone can make a file that installs
over them: take them only from this repository. A real release will use a private key.

## Building

`docs/BUILD.md` explains the tools. The sources keep the name AbsentMotion so that its new versions merge easily; `brand/brand.properties`
and `tools/brand.py` put this app's name, id, version and logo in just before a build. The workflows are `.github/workflows/android.yml`,
`windows.yml` and, for `work/**` branches, `check.yml`.

## Licence and credits

Based on AbsentMotion by the AbsentMotion authors, <https://github.com/Comett1225/AbsentMotion>, under the Apache License 2.0. This fork is
under the same licence: see [`LICENSE`](LICENSE) and [`NOTICE`](NOTICE). Other people's software, models, fonts and pictures are listed in
[`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md), and icons in [`docs/ICON_SOURCES.md`](docs/ICON_SOURCES.md).

Product names and trademarks belong to their owners.
