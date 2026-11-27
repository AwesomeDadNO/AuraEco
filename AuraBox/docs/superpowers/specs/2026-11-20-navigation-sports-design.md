# Navigation and Sportmonks Design

## Intent

Keep detail-page heroes visually fixed during horizontal remote navigation, make AuraAmp's mini player reachable with one downward navigation step from music content, and replace AuraSports demo matches with Sportmonks data.

## Approach

- Observe focus for the hero action row as one group. Reset vertical position only when focus enters the group from outside.
- Give music cards an explicit downward focus target on the mini player's “Åpne spiller” action.
- Read the Sportmonks token from git-ignored local configuration, seed it into encrypted app storage, and use the existing date and in-play endpoints with participants, scores, league, state, and periods.

## Constraints

- Never log or render API tokens.
- Keep the manual Sportmonks token setting as an override.
- Cache the daily schedule for five minutes and poll in-play data once per minute.
- Install only on the 1080p emulator for this iteration.

