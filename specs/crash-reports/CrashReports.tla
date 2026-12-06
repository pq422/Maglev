-------------------------- MODULE CrashReports --------------------------
(* A bounded abstraction of retained local crash records. *)
VARIABLES saved, seen, visible
vars == <<saved, seen, visible>>

TypeOK == /\ saved \in BOOLEAN /\ seen \in BOOLEAN /\ visible \in BOOLEAN
Init == /\ saved = FALSE /\ seen = FALSE /\ visible = FALSE
CrashSaved == /\ saved = FALSE /\ saved' = TRUE /\ UNCHANGED <<seen, visible>>
OpenApp == /\ saved /\ ~seen /\ seen' = TRUE /\ visible' = TRUE /\ UNCHANGED saved
Dismiss == /\ visible /\ visible' = FALSE /\ UNCHANGED <<saved, seen>>
CloseWithoutOpening == UNCHANGED vars
Next == CrashSaved \/ OpenApp \/ Dismiss \/ CloseWithoutOpening
Spec == Init /\ [][Next]_vars

(* Surfacing is one-shot, but saved diagnostics remain available to export. *)
ShownWasSaved == visible => saved
NeverForgetSaved == saved => saved
=============================================================================
