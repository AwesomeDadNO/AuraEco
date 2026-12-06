# Video control visibility

Requested: shared ten-second inactivity limit, touch toggle, mouse-motion reveal, TV D-pad reveal and Back dismissal. Applies to Android mobile, Android TV and desktop; iOS remains deferred.

Root cause: Media3Video always rendered controls. Desktop and TV timers were conditional on playback/frame/options state, so paused or open-option overlays could remain indefinitely.

Implementation: one common monotonic input deadline and composable timeout, independent of playback progress and pause. Input refreshes the deadline; blank-video taps toggle visibility without consuming child controls. Back first hides the controls, then preserves the existing exit behavior when hidden. Option menus are disposed with the overlay at timeout.

Validation: timestamp boundary and renewed-input tests; actual Compose ten-second timer during repeated position updates, then tap-to-show and tap-to-hide; compile Android, TV and desktop. Mobile validation package build 100. Physical installation pending device availability.
