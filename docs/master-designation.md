# Master-brain designation — design (2026-12-30)

the owner's requirement, his words: "in the interface of
the Homestead helper we need to be able to designate
the master control brain that is in charge of the
heater control. This way I can switch it between my
laptop, my phone, Tony's phone or the Pi."

Ticket 895 (house build) and Ticket 902 Stage 3 (the
public Helper's device model, where this generalizes
to a per-device control role).

## 1. The designation is a seat fact

One record, read by every brain, written only by an
explicit act in an interface:

  seat: the policy record (heater-policy seat) —
        the one record every controller already reads
        every cycle (phone policy(), the Pi's feed
        fetch, the the desktop logger's seated policy file).
  fields:
    master_holder  "desktop" | "phone:<phone_id>" |
                   "pi" | absent
    master_ts      epoch seconds of the switch
    master_set_by  who made the switch (a brain id)

Absent = no designation: the standing hierarchy
governs exactly as today (the phone app is the
primary brain when present; stand-ins behind it).
The designation is ADDITIVE: it names the primary;
it does not create a new arbitration system.

Every policy writer must carry the master fields
forward on every write (the partial-write clobber
law). Writers: the app's writePolicyRow (carries
them from this build), the collector's policy
carry-forward and heater_band.py (IT touch, below).

## 2. Obedience

A brain actuates only when ALL of these hold:
  (a) it holds the control lease, or the lease is
      free/expired and it claims it — the standing
      lease law, unchanged;
  (b) designation: it IS the designee, or no
      designation exists, or FAILOVER (section 3).

A non-designee brain keeps cycling and judging, and
posts its loop-state rows as observations
(decision "observe_not_master" on the phone,
stance DESIGNATED_OTHER on the Pi). It never sends
a frame. Its manual path is unaffected: the owner's hand
in the app is the owner's, not the brain's (the manual
command law stands as built).

## 2A. Manual precedence — the layer above mastership

the owner's binding amendment (2026-12-30), his words:
"Manual heater adjustments always take precedent no
matter what device is in charge. If the Pi is in
charge and Tony is at work and she turns the heater
off then it should turn the heater off."

The designation governs ONLY the automatic brain.
A manual adjustment from any authorized device —
the owner's phone, the second phone's phone, the laptop — executes
regardless of which brain is designated master, and
the designated master must RESPECT the manual state
rather than override it or immediately reverse it.
the second phone's manual off while the Pi is master turns the
heater off, full stop.

How the law binds each layer:
  - Execution: manual commands never pass the
    designation gate on any device (in the phone
    line since v3.75 they run ahead of the brain's
    obedience branch, under the standing manual
    safety gates and the 1-minute TTL).
  - Respect: a manual state, once it stands, is a
    standing instruction to whichever brain is
    master: no override, no immediate reversal.
    Auto control resumes only through the release
    roads: a policy write newer than the manual
    act, a further manual act (which re-holds at
    the new state), or the master's own resume act
    where one exists. The safety ceiling stands
    above the hold, as it stands above everything.
  - Adoption is a separate question from respect,
    and it is NOT automatic for a human master
    (the owner's correction, 2026-12-30): "Not
    automatically. It should show the master an
    option to accept the new setting or not. — in
    the case of the Pi, it always accepts what any
    slave asks it to do." Two adoptions must not be
    confused: the EXPECTATION adoption (the
    accounting law's bookkeeping — the master takes
    the accounted act as its baseline expectation
    so it does not cry hand-change) is automatic
    everywhere, as it has been since 2026-12-28.
    The SETTING adoption — taking the manual act
    as the master's own standing setting, the state
    its auto will thereafter maintain — is where
    the choice lives:
      * Master = the Pi: no option, no prompt. The
        Pi always accepts what any slave asks it to
        do; setting adoption is automatic.
      * Master = a person's phone: the master
        DEFAULTS TO AUTO-ACCEPT (the owner's refinement,
        2026-12-30: "the Master defaults to
        auto-accept"). The new setting is adopted
        automatically by default; the master is
        shown the new setting with the option to
        REFUSE it. The option is a chance to decline,
        not an approval gate: nothing waits on the
        master, and silence adopts. Declining
        restores the master's own prior setting as
        the standing setting, and its auto thereafter
        judges the world against that setting, as a
        thermostat master does. (This supersedes the
        earlier same-day framing in which an
        unanswered option held the master: there is
        no unanswered state — adoption is the
        default, refusal is the act.) Stated against
        the hold, precisely: for a phone master the
        manual_hold is the INTERIM state while the
        option stands open, never the resting state —
        unanswered, it resolves to ADOPTED, the hold
        releasing into auto under the adopted
        setting; only an active Decline leaves the
        master's own setting standing, the hold then
        releasing into the master's own law.
    The option governs ADOPTION, never execution:
    the manual command itself has already executed
    under manual precedence before any option is
    shown.
  - Accounting is what makes both possible: a
    manual act issued through an app is signed into
    the shared record (the 2026-12-28 accounting
    law), so the master can tell a household hand
    from a stranger's change — and can be shown
    whose act it is being asked to adopt. An
    unaccounted change keeps the standing treatment
    (the master's manual-wins suspension), which is
    respect by the other road: auto stops until
    released.

Implementation standing:
  - Pi (built 2026-12-30): while designated master,
    an accounted manual step engages manual_hold at
    the observed state; decide() is replaced by the
    hold (the ceiling branch still runs) until a
    release road fires; and setting adoption is
    automatic — the Pi always accepts what any
    slave asks it to do, per the owner's correction; no
    option exists on this road and none is shown.
    Logged per cycle and at every engage/release.
    Inert until a designation names the Pi, so the
    shadow's comparison law is untouched.
  - Phone line: manual execution is already
    designation-exempt (v3.75); respect for a
    designated phone master rides the standing
    mechanisms today — the override for levels, the
    suspension for unaccounted changes — and the
    design names the completion a designated phone
    master takes next, now with the owner's correction
    folded into its spec: the manual_hold keyed on
    the accounting record (so an in-app manual off
    is never relit by the phone's own auto while
    that phone is master), PLUS the decline option
    on the master phone itself — the new setting
    shown as adopted-by-default, named with the act
    and whose it was ("the second phone turned the heater off —
    now the standing setting" with a Decline
    control), Decline restoring the master's own
    prior setting. No approval is ever awaited; the
    option is the master's alone, and no other
    device is prompted. The build spec states the
    resolution explicitly: the hold the option rides
    on is interim — unanswered, the option resolves
    to adopted and the hold releases into auto under
    the adopted setting; only an active Decline
    leaves the master's own setting standing.
  - the desktop logger: the same law enters its source with its
    next seating, which waits on the owner's word to run
    it at all.

## 3. Failover — designation does not repeal absence

Designation sets who the primary is; the absence
rules still decide who may stand in. A non-designee
may actuate (under the lease, as a stand-in) only
when the designee is GENUINELY ABSENT: no positive
evidence of the designee's brain within the standing
absence threshold (900 s, the house's EXPECT_STALE /
ABSENT_MS constant).

The evidence standard is asymmetric, deliberately:
failover requires POSITIVE stale evidence — a
liveness timestamp that exists and is old. A judge
that cannot read any liveness for the designee
cannot declare absence; it obeys the designation
and observes. Ignorance never triggers a takeover;
only a witnessed silence does.

Liveness evidence, per designee, from what each
judge can actually read:
  - designee = Pi: pi_witness_ts (the Pi posts its
    witness fact to the seat every 5 minutes; the
    feed surfaces it in dash.policy). Positive and
    readable by the phones once IT's feed surface
    lands (the v3.74 dependency).
  - designee = a phone: that phone's loop-state
    posts and lease accounting in the seat (the Pi
    judges by these today — its PHONE_RECENT logic);
    the phones judge each other by the brain board
    (section 5).
  - designee = the desktop logger: its loop-state posts in the
    seat; the brain board (section 5) generalizes.

## 4. The switch — no double-control window

A switch is one policy write (master_holder,
master_ts, master_set_by) made from an interface.
Handover:
  1. The old master reads the designation on its
     normal cycle (<= 60 s on the Pi, a brain tick
     on the phones) and stops actuating at that
     read; it stops renewing its lease from that
     post on.
  2. The new master actuates only through the
     lease: its claim (since = now) seats over the
     old tenure under the collector's standing
     merge (a newer claim from a different holder
     seats as posted).
  3. The overlap is therefore bounded by the old
     master's read latency, and inside it the
     shared 5-minute step clamp (the lease's
     last-step clock, both sides) still governs —
     the house's accepted residual: at most one
     extra step inside the clamp window, never
     opposing commands, never a safety case.
No switch can land on an ineligible brain (section
5's board gates the interface), so there is no
switch-to-nobody state: if the designee later dies,
section 3's failover is the road back.

## 5. Eligibility — shown honestly, gated at the tap

A candidate is designatable only when its brain is
actually running AND control-eligible. Source: a
brain board in the feed — dash.brains — built by
the feed builder from brain-heartbeat rows each
brain posts to the upload road
(kind "brain-heartbeat": {brain_id, ts,
control_eligible, build}). A candidate reads
ELIGIBLE when its heartbeat is fresh (<= 900 s)
and control_eligible is true. The interface shows,
per candidate, the state and the reason in plain
words; an ineligible candidate's switch button is
absent (not greyed — absent), so a switch cannot
land on a brain that is not there.

Eligibility is computed per candidate from its freshest heartbeat: fresh and control-eligible, shown with a switch control; anything else, shown with its reason and no control.

## 6. Status

The designation, the obedience branch, the manual-precedence
hold, and the interface (a radio list with honest eligibility)
are implemented in the app as of the 1.1 public release; the
worked example deployment runs the phone as its standing
primary while its own designation stands unset.