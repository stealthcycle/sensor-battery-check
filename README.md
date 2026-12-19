# Sensor Battery Check

A web app for checking the battery levels of Bluetooth cycling sensors: heart rate straps, speed and cadence sensors, power meters, Garmin Varia radars and 12-speed Shimano Di2. It looks like the [Tyre Pressure Calculator](https://github.com/stealthcycle/tyre-pressure-calc).

- Reads the standard Bluetooth Battery Service through Web Bluetooth.
- Rename sensors and change their type. Sensors and every reading are saved in the browser's IndexedDB database, with export and import of a JSON backup.
- Works in Chrome and Edge on Android, Windows, Mac and ChromeOS. On iPhone and iPad use the Bluefy browser.
- Add `?demo` to the address to try it with simulated sensors.
