# Screen Wording Index

What each gig app really says on screen, so the readers in `capture/parsers` and `OfferStateTracker.kt`
match real wording. Last checked: **December 27, 2026**.

- **Seen** = transcribed from a screenshot (help page, store listing, or a driver).
- **Text** = named in the app's own help page; the full screen was not shown.
- **Guide** = from a driver blog; may be older than the current app.
- **Needed** = no reliable source yet. Do not guess; get a driver screenshot.

Confidence tags:

- **CONFIRMED** = official help page or store listing, a real driver screenshot, or 2+ independent sources from the last 6 months. Seen and Text rows are CONFIRMED.
- **PROVISIONAL** = single source, older than 6 months, or wording that varies. Guide rows are PROVISIONAL. Use only as a soft fallback until a real-device screenshot confirms it.

Source rules: read the page or screenshot directly. AI-written articles, search summaries, and content
farms never count as evidence. A list without links is a lead, not proof. Record the source date when shown.

Never add customer names, addresses, or phone numbers here. Seen and Text wording from store
listings and help pages is mostly iOS; the Android app can differ.

## DoorDash (Dasher)

| Screen | Wording | Status |
|---|---|---|
| Offer | `Decline` · `$11.00` `Guaranteed` or `Guaranteed (incl. tips)` · `2.9 mi` · `Deliver by 8:22 PM` · `Pickup` / `Restaurant pickup` · store · `Customer dropoff` · `Accept` + countdown | Seen [1][2] |
| Priority offer | `High pay order!` / `High paying order!` · `Your Platinum level gave you priority for this order.` | Seen [2][3] |
| Text read above an offer | `This dash` · `Help` · `High pay for Platinum` (full layout not shown) | Driver's offer log, Dec 27, 2026 |
| Added order | `+$7.75` `Guaranteed` · `Additional 2.8 mi` · `Add to route` | Seen [2] |
| Arrive / navigate | `Slide upon arrival` | Text [4] |
| Drop-off | `Delivery for` · `Leave it at the door` · `Complete delivery steps` · `$5.00 this order` · `$0.00 this dash` | Seen [5] |
| Drop-off photo | `No-contact delivery` · `Take a photo` · `Complete delivery` · `Handed order directly to customer` | Seen [5] |
| Help menu | `Issue with store` · `I have an issue` · `Safety issues` | Seen [6] |
| Long wait | `Order has long wait time` · `Resolution options` · `Unassign with no pay` or `Worry-free unassign with no pay` · `Your Completion Rate will not be affected.` · `Unassign order` or `Continue` | Seen [6], driver |
| Regular unassign | `Confirm your unassign` · `You would be unassigning from:` · `Confirm Unassign` · `Exit` | Seen, driver |
| Safety unassign | `You were unassigned from the order to keep you safe from verbal abuse in chat` · `You'll receive half pay, which is $14.00.` | Seen [7] |
| Canceled (safety) | `This order was canceled` · `Half pay` · `Ratings` `None impacted` | Seen, driver |
| Canceled (customer issue) | `This order is being canceled due to a customer issue` · `You will receive half pay for this order.` | Seen, driver |
| After each delivery | `This dash so far` · `$22.15` · `Total online time` `23 min` · `Offers accepted` `1 out of 2` · `This offer` · `DoorDash pay` (heading) · `Base pay` · `Customer tips` · `Continue dashing` | Seen, driver [36] |
| Another stacked order | Address · `Deliver at 1:47 PM` · `Instructions` · `Order Details` · `Call Store` · `Jump to this task` | Seen, driver [36] |
| Photo task | `Order food and take photos` · `Est 27 min · 0.69 mi` · `Task instructions` · `Continue to task` · `Directions` | Seen, driver [36] |
| Dash recap (newer) | `Dash summary` · `$101.67` · `Total online time` · `Offers accepted` `8 out of 36` · `Earnings this week` · `See your Driving Insights` · `Schedule next dash` | Seen, driver [36] |
| Week detail | `Mar 16–22` · `$1,677.35` · `Active time in California` · `Dash time` · `Completed deliveries` · `Dashes` · `Monday, Mar 16` `$79.75` | Seen, 3 drivers [36] |
| Dash recap | `Dash Summary` · `$53.00` · `Weekly goal` · `Total online time` `1 hr 2 min` · `Offers accepted` `3 out of 3` · `Done` | Seen [8] |
| Weekly summary | `Earnings` · `This week` `$82.60` · `Active 9 hrs 46 min` · `Dashed 10 hrs 4 min` · `Earnings history` | Seen [8] |
| Ratings | `Acceptance rate` · `Completion rate` · `Customer rating` · `On time or early` · `Deliveries last 30 days` · `Lifetime deliveries` | Seen [3] |
| Overall rating (pilot) | Adds quality rate and a total score | Text [9] |
| Store buttons | `Arrived at store` to start waiting · `Confirm pickup` when done | Told by driver, Dec 28, 2026 |
| Task list for a stacked order | Stops with type, store or customer, address, `Pick up by` / `Deliver by`; exact layout unknown | **Needed** for StackPilot |
| After `Confirm Unassign` | | **Needed** |
| Store-canceled order | | **Needed** |

Rule: if a customer or merchant cancels, "it will not affect your completion rate" [30].

## Uber Eats (Uber Driver)

| Screen | Wording | Status |
|---|---|---|
| Offer | `Delivery` · `Exclusive` · `$12.34` · `Expected tip included` / `Includes expected tip` · `4 min (2.2 mi) total` · store · area · `Accept` | Seen [10] |
| Offer (`Confirm` button) | `Delivery (2)` · pay · `1 hr 12 min (11.5 mi) total` · store · area · `Confirm` · `X` to close | Seen, UK driver, Android [36] |
| Navigation | `1.2 miles` street · `4 min` `1.3 mi` · `Pickup Pizza Shop` | Seen [10] |
| Weekly earnings | `Earnings` · date range · `$645.99` · `Online` `23h 32m` · `Trips` · `Points` · `See details` · `Balance:` · `Cash out` | Seen [10] |
| Badges | `Exclusive` (with `Accept`) · `Guaranteed` (tip protected) | Guide [23] |
| Trip Radar | `Trip Radar` · `New Offers` · `Radar` · `$4.05` · `includes expected tip` · `33 min (5.0 mi) total` · `All caught up`; button `Match` | Guide, 2023 screenshot [24], [23] |
| Pickup / drop-off | `Navigate` · `Start Trip` · `Complete Trip` (swipe) | Guide, 2021 [25] |
| Cancel reason | `Excessive wait time` | Guide [26] |
| Canceled by customer or store | A pop-up appears; exact wording unknown | **Needed** |
| Ratings | Acceptance rate and cancellation rate, last 100 requests; Trip Radar does not count toward acceptance | Guide [23] |
| Added order, drop-off steps, trip recap | | **Needed** |

## Instacart (Shopper)

| Screen | Wording | Status |
|---|---|---|
| Batch offer | `$32.90` · `$22.90 batch earnings + $10 tip` · `Earnings estimate` · `1 full service order` · `32 items (37 units)` · `4.1 miles` · `Heavy order pay included` · `Slide to accept` | Seen [11] |
| Batch offer (help page) | `$13.89` · `Est. 5.8mi` · `1 Shop & Deliver` · `Accept` | Seen [12] |
| Batch list | `12 available batches` | Seen [11] |
| Shopping | `To-Do` · `In Review` · `Done` | Seen [11] |
| Weekly earnings | `Current balance` · `Batch earnings` · `Batch pay` · `Final tips` · `Pending tips` · `Weekly earnings` · `Current week` | Seen [11][12] |
| Canceled for inactivity | `Batch canceled due to inactivity` · `This time it won't affect your cancellation rate.` · `Close` · `Find more batches` | Seen, driver, Android [36] |
| Batch list card | `1 available batch` · `$21.37` · `2 shop and deliver` · `4.3 mi` · `36 items (67 units)` · store · address | Seen, driver, Android [36] |
| Added order, drop-off, cancel batch, customer canceled, batch summary, ratings | | **Needed** |

## Grubhub (Grubhub for Drivers)

| Screen | Wording | Status |
|---|---|---|
| Offer | `Reject` · `Food delivery` · store · `$18.78` · `$13.58 + $5.20 tip` · `2.1` `miles` · `34` `minutes` · `$8.94` `per mile` · `Accept` `:57` | Seen [13] |
| Waiting | `Tasks` · `Taking offers` · `No upcoming tasks` | Seen [13] |
| Offer (other layout) | `New offer` · store · address · `8 mi total` `$9.68` · `Accept offer` · `Reject offer` | Guide, screenshot [27] |
| Reject reasons | `Offer is just too low` · `Offer too low for distance` · `Delivery address too far` · `I'm on another job` | Guide, screenshot [27] |
| Go online / offline | `Ready to deliver?` · `Done for now?` · `Unavailable` · `Taking offers` | Guide, screenshot [27] |
| Pickup | `Arrived` · `Get order` · `Leaving` · `There's a problem` | Text [28]; Guide, screenshot [27] |
| Unassign | `There's a problem` > `What's the problem?` > `I can't deliver this order` > `Why can't you deliver this order?` > reason | Guide, screenshot [27] |
| Canceled | Partial pay may apply before pickup; full offer after pickup. Screen wording unknown | **Needed**; rule [29] |
| Earnings | `Delivery pay` · `Tips` · `GH contribution` · `Adjustment pay` · `Mission pay` · `Acceptance rate` | Guide, screenshot [27] |
| Drop-off code | `Delivery code` · `Contact customer` · `ask them for their 2-digit delivery code` · `Can't find the customer?` · `Text` · `Call` · `Enter delivery code` · `There's a problem` | Seen, driver [36] |
| Violation | `Violation Details` · `Current violations` · `High number of reassignments` · `A significant number of your orders were unassigned in the driver app in the past 7 days.` · `I understand` | Seen, 2 drivers, 2024 [36] |
| Shopping | `Shopping list` · `To Do` `Pending` `Done` · `Done shopping` · `There's a problem` | Seen [13] |
| Ratings | Offer Commitment Rate · On-time Arrival at Merchant Rate · Schedule Commitment Rate; levels Partner, Pro, Premier | Text [14] |
| Added order, drop-off, after an unassign, delivery recap | | **Needed** |

## Walmart Spark

| Screen | Wording | Status |
|---|---|---|
| Offer | `Just for you` (round robin, with timer) · first come, first serve · `ACCEPT` · `Reject` | Text [15] |
| Trip details | `Estimated Total` · `Delivery` · `Extra Earnings` · `3 stops` · `3.7 miles` · `35 mins` · `curbside pickup` | Seen [16] |
| Pickup | `START TRIP` · `NAVIGATE` · `PICKUP NOTES` · `CONFIRM ARRIVAL` · `My Parking Spot` · `START SCANNING LABELS` · `START DELIVERY` | Text [17] |
| Shopping | `START SHOPPING` · `CAN'T FIND ITEM` · `You're done shopping!` · `Exit Pass` · `I'VE LEFT THE STORE` | Text [18] |
| Drop-off | `AT DROP-OFF LOCATION` · `CONFIRM DROP-OFF` · `COMPLETE DROP-OFF` (passcode) | Text [19] |
| Cancel | `Cancel trip` · `Cancel Current Trip` · reason · `Continue` · `Cancel trip` | Text [20] |
| Trip changed | Trip Update notification; pay, stops, miles, or items can change | Text [20] |
| Return | `Delivery Issues` · `SUBMIT` · `CODE CONFIRMED` · `COMPLETE RETURN` | Text [21] |
| Earnings | `Confirmed Earnings` · week range · trip receipts | Text [22] |
| Real offer card, after a cancel, store or customer cancel, My Metrics screen | | **Needed** |

## Second-source cross-check (December 27, 2026)

A second wording sheet (compiled by Gemini from public reports, without links or dates) was compared
with this index. Its strings are treated as leads, so a string is CONFIRMED only when an official page or real screenshot also shows it.

### Added

| App | String | Tag | Basis |
|---|---|---|---|
| DoorDash | `Red Card`, multiple-order, equipment, and alcohol indicators on offers | CONFIRMED | [1] |
| DoorDash | `Unassign from an order` (before pickup) · `Cancel an order` (after pickup) · `Report customer` | CONFIRMED | [7] |
| DoorDash | `Contract Violation` entries in the Ratings tab | CONFIRMED | [31] |
| DoorDash | `Arrived at Store` | PROVISIONAL | Sheet only; the reader already uses it |
| DoorDash | `This dash so far` recap after a delivery | CONFIRMED | Driver screenshot [36] |
| DoorDash | `Jump to this task` on another stacked order | CONFIRMED | Driver screenshot [36]. That it is required before unassigning is still PROVISIONAL |
| DoorDash | Week detail: `Active time` · `Dash time` · `Completed deliveries` · `Dashes` | CONFIRMED | 3 driver screenshots [36] |
| DoorDash | Week detail, expanded: `DoorDash pay` · `DoorDash tips` · `Other pay` | PROVISIONAL | Sheet, plus a ProductLab picture marked "not an actual DoorDash screen" that says `Customer tips` |
| Uber Eats | `I have the order` (swipe at pickup) | PROVISIONAL | Official page [32] refuses automated reading; seen only in a search summary |
| Uber Eats | Traffic cone icon for hazards | PROVISIONAL | Sheet only; Uber confirms hazard reports, not the icon |
| Uber Eats | Contact: slide up, then phone or chat icon | PROVISIONAL | Sheet only |
| Uber Eats | Photo, signature, or ID check at drop-off | PROVISIONAL | Sheet only |
| Instacart | `Account` > `Batch eligibility` | CONFIRMED | [33] |
| Instacart | `Cancel Batch` on the order screen | PROVISIONAL | Official, but from 2020 [34] |
| Instacart | All items out of stock: no effect on cancellation rate | PROVISIONAL | Official, but from 2020 [34] |
| Instacart | `Batch Details` title · `Cancel Order` · `Get Help` > `Help with batch` · `Forgot shopper card` | PROVISIONAL | Sheet only |
| Instacart | `Shopper Arriving` · `Delivery Completed` · `big and bulky` | PROVISIONAL | Sheet only; may be customer-side wording |
| Grubhub | `your order has been reassigned` | PROVISIONAL | Sheet only |
| Grubhub | `Enter delivery code` · `There's a problem` at drop-off | CONFIRMED | Driver screenshot [36] |
| Grubhub | `can't get code` · `customer can't find code` · `can't contact customer` · 3-minute timer | PROVISIONAL | Sheet only |
| Spark | `Settings` > `Offer Modification Fee Disclosure` | CONFIRMED | [20] |

### Already here, now matched by the second sheet

| App | String | Tag |
|---|---|---|
| DoorDash | `Add to route` · `Deliver by` · `Issue with store` · `I have an issue` · `Safety issues` · `Unassign with no pay` · `Unassign order` · `Worry-free unassign` | CONFIRMED |
| DoorDash | `Acceptance rate` · `Completion rate` · `Customer rating` | CONFIRMED |
| Uber Eats | `Exclusive` with `Accept` | CONFIRMED |
| Uber Eats | `Trip Radar` with `Match` | PROVISIONAL: 2023 screenshot [24]; `Match` only from an app vendor's blog [23] |
| Grubhub | `There's a problem` | CONFIRMED [13] |
| Grubhub | `I can't deliver this order` | PROVISIONAL: undated guide screenshot [27] |
| Spark | `Cancel trip` · `Cancel Current Trip` · `Continue` · `Trip Update` · `Trip receipts` · `Earnings History` · `Menu` > `Trips` | CONFIRMED |

### Conflicts to settle before changing readers

| # | Conflict | Handling |
|---|---|---|
| 1 | DoorDash `Unassign with no pay` appears on both penalized and protected unassigns. | Never decide from this label. Use the line `Your Completion Rate will not be affected.` |
| 2 | The sheet says `Guaranteed pay`. Real offer screens show `Guaranteed` or `Guaranteed (incl. tips)`. | `Guaranteed pay` is help-page wording. Keep the screen wording. |
| 3 | Pickup: `Arrived at Store` (sheet) or `Slide upon arrival` [4]. | Keep both until a screenshot settles it. |
| 4 | Recap: `This dash so far` (after a delivery) or `Dash Summary` (end of dash) [8]. | Different screens. Keep separate. |
| 5 | Weekly: `Active time` / `Dash time` (sheet) or `Active 9 hrs 46 min` / `Dashed 10 hrs 4 min` [8]. | Settled: the first is the week detail, the second is the overview. Both are rejected as offers. |
| 6 | `On-Time Rate` (sheet) or `On time or early` [3]. | Both are real. DoorDash is moving to the new name in pilot areas [35]. |
| 7 | Grubhub unassign affects Acceptance Rate / Program Level (sheet) or Offer Commitment Rate [14]. | The official FAQ names Offer Commitment Rate; Acceptance rate also shows on the Earnings screen [27]. Do not map either to DoorDash Completion Rate. |
| 8 | Uber `Star Rating` (sheet) or satisfaction rate (driver guide). | Needs a screenshot. |
| 9 | Instacart accept control: `Accept` [12] or `Slide to accept` [11]. | Both are supported. |
| 10 | Grubhub calls an unassign a `reassignment`; too many in 7 days is a violation, and 3 current violations suspend the account. | Warning screen only. It never unassigns an order in the app. |

### Reader gaps

Fixed:

- **Added orders:** unassigning or finishing one keeps the other order tracked.
- **Uber Eats:** offers with a `Confirm` button are read.
- **Grubhub:** the delivery code screen counts as an active trip.
- **DoorDash:** another stacked order's address, items, and notes are ignored. A street address is never saved as a store name. Base pay is read under the `DoorDash pay` heading.
- **Instacart:** `Batch canceled due to inactivity` removes the batch without a penalty.
- **Offer Check (web):** earnings summaries are rejected instead of graded.

Still open:

- **Two orders in one offer:** they share one pay amount, so unassigning one still removes both. Needs a screenshot from after the unassign.
- **Uber Eats:** `I have the order` is not read as an active trip.
- **Grubhub:** `your order has been reassigned` is not read as an unassign.
- **Instacart:** "This time" suggests a later inactivity cancel does count. That wording is unknown.
- **Uber Eats outside the US:** pay in `£` is not read; only `$` is.

## Not wired up yet

- Dash Summary, weekly earnings, and ratings screens are recognized as "not an offer" only. They are not imported.
- DoorDash half pay is recorded from the amount shown, or as half the offer (estimate). DoorDash does not publish the
  formula, so this needs checking against a real canceled order. Partial pay in the other apps is not recorded.
- Spark trip updates do not change the logged offer.

## Source dates

| Source | Date |
|---|---|
| DoorDash blog pages [2][4][8] | June 12, November 18, and December 23, 2026 |
| Grubhub driver pages [28][29] | October 30, 2025 and January 23, 2026 |
| Spark help articles [15][17]-[22] | Updated between 3 weeks and 11 months ago |
| Instacart Cancel Batch post [34] | Published 2020, edited 2021 |
| Store listings [10][11][13][16] | Live now, but the pictures can be older (Instacart's shows 2021) |
| Driver guides | [25] 2021, [24] 2023, [23][26] late 2026 (app vendor blog), [27] undated |
| DoorDash help articles, Instacart [12][33] | No date shown |
| Driver screenshots [36] | Grubhub violations 2024. The week details' weekdays fit 2026 (also 2020). Others show no year |

## Sources

Uber's delivery help pages and Grubhub's support center refuse automated reading, so they were not used.

1. https://help.doordash.com/en-au/dashers/article/redesigned-accept-modal
2. https://dasher.doordash.com/en-ca/blog/batched-offers-explained
3. https://help.doordash.com/en-us/dashers/article/dasher-rewards-program-pilot
4. https://dasher.doordash.com/en-ca/blog/how-to-use-dasher-app
5. https://help.doordash.com/en-nz/dashers/article/dasher-no-contact-delivery-requests
6. https://help.doordash.com/en-us/dashers/article/how-can-i-unassign-myself-from-an-order
7. https://help.doordash.com/en-au/dashers/article/safechat
8. https://dasher.doordash.com/en-us/blog/earnings-goal-tracker
9. https://help.doordash.com/en-ca/dashers/article/overall-dasher-rating
10. https://apps.apple.com/us/app/id1131342792
11. https://apps.apple.com/us/app/id1454056744
12. https://company.instacart.com/en-us/shoppers/shopper-earnings
13. https://apps.apple.com/us/app/id1452071632
14. https://driver.grubhub.com/?p=1036
15. https://sparkdriverapp-walmart.helpdocs.io/l/en/article/pmpzf3r7s7-understanding-offer-types
16. https://apps.apple.com/us/app/id1483998235
17. https://sparkdriverapp-walmart.helpdocs.io/l/en/article/8rm6c03tzi-picking-up-a-curbside-order
18. https://sparkdriverapp-walmart.helpdocs.io/l/en/article/el2mg4pv0m-shopping-delivery-overview
19. https://sparkdriverapp-walmart.helpdocs.io/l/en/article/eguasqm9e4-delivering-an-order
20. https://sparkdriverapp-walmart.helpdocs.io/l/en/article/vm7xk7sft5-canceling-trips-and-trip-updates
21. https://sparkdriverapp-walmart.helpdocs.io/l/en/article/7umrkeyi67-returning-an-order
22. https://sparkdriverapp-walmart.helpdocs.io/l/en/article/m42drex3qj-navigating-the-earnings-tab
23. https://www.driverpal.app/blog/read-uber-eats-offer-card/
24. https://financialpanther.com/uber-eats-trip-radar/
25. https://www.courierhacker.com/food-delivery/complete-guide-on-how-to-deliver-with-uber-eats/
26. https://www.driverpal.app/blog/paid-for-cancelled-delivery-order/
27. https://www.yourgigeconomist.com/grubhub-drivers.html
28. https://driver.grubhub.com/delivery-app/
29. https://driver.grubhub.com/faq/
30. https://help.doordash.com/en-us/dashers/article/time-earnings-mode
31. https://help.doordash.com/en-us/dashers/article/dasher-contract-violations-faqs
32. https://www.uber.com/drive/delivery/basics/how-to-deliver/
33. https://company.instacart.com/shoppers/access-batches
34. https://company.instacart.com/shopper-community/new-updates-and-support-for-the-shopper-community
35. https://help.doordash.com/en-us/dashers/article/dasher-ratings-explained
36. Public driver screenshots collected by the project owner, December 27, 2026. Original links not recorded. Names and addresses removed.
