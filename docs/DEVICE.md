# Device setup notes

Context that matters when testing the app on the actual Fire TV Stick.

## Hardware / OS

- Amazon Fire TV Stick 4K (1st gen), model **AFTMM** ("mantis").
- Fire OS 6.7.1.1 (NS6711) = Android 7.1 / **API 25**, **armeabi-v7a**, 1.5 GB RAM.

## ADB

```bash
adb connect <IP>:5555     # the TV must have ADB debugging enabled
adb devices
```
If it says `no route to host`, the TV is asleep or ADB is off.

## Existing environment on the device

- Custom launcher (`tv.dumbtv.home`) holding the home screen.
- A local DNS filter (personalDNSfilter) running as an always-on VPN, blocking Amazon
  telemetry/OTA. **It can break playback if it blocks the stream CDNs.**
- Whitelisted apps in the DNS filter already include football/IPTV apps.

### Hosts that must resolve for the app to work

```
futbol-libre.app
librefutboltv.sx
streamtp99a.sbs
la18hd.su
streamxhd1.com
*.domhsd.com
*.futvivosk.com
rojadirecta.st
tvrojadirecta.info
pirlotv.la
alangulotv.cx
```

If a match page loads but the stream does not, check the DNS filter log first.

## Time

The app always shows `America/Guayaquil` (UTC-5). If the device clock is wrong,
"LIVE" detection breaks — keep automatic time on.
