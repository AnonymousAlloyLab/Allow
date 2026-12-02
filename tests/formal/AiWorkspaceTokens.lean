import Allow.AiWorkspaceTokens
import Lean.Util.CollectAxioms
import Lean.Elab.Command

open Allow.AiWorkspaceTokens

example (s t : State) (scope now : Nat) (enabled live valid : Bool)
    (h : redeem s scope now enabled live valid = some t) :
    t.pending = false ∧ t.owner = some scope ∧ t.expires = s.expires :=
  grant_is_bound s t scope now enabled live valid h

example (s : State) (scope now : Nat) (enabled live valid : Bool) (h : s.pending = false) :
    redeem s scope now enabled live valid = none :=
  spent_denied s scope now enabled live valid h

example (s : State) (owner other now : Nat) (enabled live : Bool)
    (h : s.owner = some owner) (foreignScope : owner ≠ other) :
    mayUse s other now enabled live = false :=
  cannot_transfer s owner other now enabled live h foreignScope

example (s : State) (scope now : Nat) (h : s.expires ≤ now) :
    mayUse s scope now true true = false :=
  expired_denied s scope now h

example (s : State) (scope now : Nat) : mayUse s scope now true false = false :=
  retired_denied s scope now

example (s : State) (scope now : Nat) (enabled live consent capacity : Bool) :
    mayDispatch s scope now enabled live consent capacity = true ↔
      ((enabled = true ∧ live = true ∧ s.owner = some scope ∧ now < s.expires) ∧
        consent = true) ∧ capacity = true :=
  dispatch_requires s scope now enabled live consent capacity

example (bound peer address route : Bool) :
    pilotTransport bound peer address route = true ↔
      ((bound = true ∧ peer = true) ∧ address = true) ∧ route = true :=
  pilot_requires_loopback bound peer address route

run_cmd do
  let allowed := #[``propext, ``Quot.sound, ``Classical.choice]
  for theoremName in #[``grant_is_bound, ``spent_denied, ``cannot_transfer, ``expired_denied,
      ``retired_denied, ``dispatch_requires, ``pilot_requires_loopback] do
    for dependency in ← Lean.collectAxioms theoremName do
      unless allowed.contains dependency do
        throwError "{theoremName} depends on unapproved axiom {dependency}"
