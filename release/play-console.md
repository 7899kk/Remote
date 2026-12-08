# AK Remote Play submission

**Store name** AK Remote  
**Short description** Control your TV over Wi-Fi with a D-pad, touchpad, and direct volume control.  
**Application ID** `dev.signal.remote`  
**Release bundle** `app/build/outputs/bundle/release/app-release.aab`

## Submission details

- Sign the release bundle with the publisher’s upload key and configure Play App Signing. The locally assembled release bundle is unsigned.
- Use the supplied logo’s square adaptation in `release/ak-remote-store-icon.png` for the store icon. Capture phone screenshots from the final signed build.
- Add the publisher’s contact to the privacy policy, publish it at a public URL, and complete the Data safety form against the final app. Pairing and remote commands in this version go to the chosen TV on the local network.
- Declare the `connectedDevice` foreground service used while a TV remote connection is active. Show how users start the connection, see the ongoing notification, and disconnect.
- Test on real Android TV / Google TV, Samsung Tizen and Fire TV hardware. Exercise cold start, pairing, reconnecting, keys, and volume on TVs with both Wi-Fi audio control and HDMI-CEC. Confirm that the Play-signed build installs from internal testing.
