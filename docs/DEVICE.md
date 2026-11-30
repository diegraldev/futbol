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
tvf90.com            # server-1 (HLS tras 1 iframe: 1.php -> /5.php)
la18hd.su            # needs Googlebot UA; 403 with a browser UA
streamxhd1.com
*.domhsd.com         # CDN of streamtp99a
*.ftlly.com          # CDN of tvf90.com
*.futvivosk.com      # CDN of streamxhd1 (IP-bound token)
*.fubo18.com         # CDN of la18hd (on public blocklists: never the only source)
```

Removed as dead/useless (they returned no playable stream and only added
latency): `rojadirecta.st`, `tvrojadirecta.info`, `pirlotv.la`, `alangulotv.cx`.

If a match page loads but the stream does not, check the DNS filter log first.
If only **some** sources fail, check the provider list above — `fubo18.com` in
particular is DNS-sinkholed by many filtered resolvers.

## Time

The app always shows `America/Guayaquil` (UTC-5). If the device clock is wrong,
"LIVE" detection breaks — keep automatic time on.
