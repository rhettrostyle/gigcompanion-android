# Driver Testing Checklist

Things to try on a real phone, and the screenshots we still need. Skip anything that doesn't come up:
**never cancel or unassign an order just to test.** Only use your phone while parked.

For any problem, send two screenshots: the gig app's screen, and what GigCompanion shows
under **Shift → Shift Offer Log**. Crop out customer names, addresses, and phone numbers.

## Before you start

- [ ] Install the newest build from https://thegigcompanion.app/download.
- [ ] Open GigCompanion and check that no permission warning shows.
- [ ] Note your DoorDash Completion Rate.
- [ ] Start a shift.

## Test now (Build 30)

- [ ] **Normal order:** accept one and deliver it. It shows once, with the right store and pay.
- [ ] **Declined offer:** shows as `Declined` and adds no pay.
- [ ] **Added order:** accept a second order mid-trip. Both show, each with its own store and pay.
- [ ] **Finish one of two orders:** the other one is still tracked.
- [ ] **Regular unassign (only if you really need one):** Completion Rate in GigCompanion goes down once.
- [ ] **Worry-free unassign:** Completion Rate in GigCompanion does not change.
- [ ] **Order canceled by the customer or store:** Completion Rate does not change.
- [ ] **Store names:** no customer address ever shows as a store name.
- [ ] **Offer Check:** upload a weekly earnings screenshot. It should ask for the offer screen, not give a grade.
- [ ] **Long shift:** after 2 or more hours with the screen off at times, the miles and shift are still there.
- [ ] **End the shift:** total pay matches DoorDash, apart from late tips.

## Foldable phones (Build 40)

- [ ] **Unfold with an offer card showing:** the card stays phone-sized and fully on screen.
- [ ] **Fold again:** the card and the floating button are still on screen.
- [ ] **Fold while typing a note:** your text is still there.

## Half pay on canceled orders (Build 29)

- [ ] **Canceled order with a dollar amount shown:** that exact amount is added, and the order shows `Canceled`.
- [ ] **Canceled order that only says "half pay":** half the offer is added and marked `(estimate)`.
- [ ] **Compare with DoorDash:** find the canceled order in your DoorDash earnings. Does its pay match?
- [ ] **No double count:** the canceled order's pay shows only once in the Shift Offer Log.
- [ ] **Canceled order with no pay:** shows `No pay` and adds nothing.

## Setup and spoken offers (Build 30)

- [ ] **New offer during a shift:** it is read aloud once, with the right pay and miles.
- [ ] **Leave the offer on screen:** it does not repeat.
- [ ] **Music or Google Maps playing:** the sound dips, then comes back.
- [ ] **On a phone call:** nothing is spoken.
- [ ] **Let screen recorders hear offers on:** start recording with internal audio, then turn the switch on. The sample is in the recording. Then try a real offer.
- [ ] **Read new offers aloud off:** offers are silent, and pin notes still speak.
- [ ] **Double-tap with Google Maps on:** goes gig app, Google Maps, GigCompanion, then your gig app. The icon always shows the next one.
- [ ] **Double-tap with Google Maps off:** goes between your gig app and GigCompanion.
- [ ] **Double-tap to GigCompanion at least 20 times**, including after an hour in DoorDash. If it ever stays blank, note whether you see "Opening GigCompanion".
- [ ] **Tap the button once:** the menu opens beside it and never covers it. Tap the button again to close it.
- [ ] **Open each app yourself** (home screen or recent apps): the icon updates within about a second.
- [ ] **Rerun native setup:** go through it, then skip it. Your settings, pins, and shifts are unchanged.
- [ ] **Google Maps card:** during an order, open Google Maps. The card shows the stop, notes, due time, and pay, and stays up. It goes away when you leave Maps.
- [ ] **Google Maps card buttons:** tap the card, then try each button. Drag the top to move it. Hide keeps it away until the next stop, or use Show info card in the floating menu.
- [ ] **Android Auto, only if a car has it:** during an order it shows the stop and notes. Between orders it shows the dash so far.
- [ ] **Android Auto:** does GigCompanion show in your car? Note whether you installed it from the website or Google Play.
- [ ] **Continue in app (last step):** opens the rest of the walkthrough in GigCompanion.

## Screenshots we need

### DoorDash (most useful)

- [ ] The screen right after you tap `Confirm Unassign`, ideally with two orders.
- [ ] An order canceled by the store.
- [ ] Any canceled order that shows half pay, including every screen after it.
- [ ] That same canceled order in your DoorDash earnings, next to its original offer amount.
- [ ] Two orders in one offer, after one of them is canceled or unassigned.

### Other apps (only if you or another driver uses them)

- [ ] **Uber Eats:** a canceled order, an added order, drop-off steps, and the trip summary.
- [ ] **Instacart:** an added order, drop-off, cancel batch, a customer cancellation, batch summary, and ratings.
- [ ] **Grubhub:** an added order, drop-off, after an unassign, "your order has been reassigned", and a delivery summary.
- [ ] **Walmart Spark:** a real offer, after a cancel, a store or customer cancellation, and My Metrics.

When a screenshot arrives, update its row in `SCREEN_WORDING_INDEX.md` and check it off here.
