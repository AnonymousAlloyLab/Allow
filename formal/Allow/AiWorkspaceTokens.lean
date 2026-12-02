namespace Allow.AiWorkspaceTokens

/-- The token marker and job attachment are modeled separately from a workspace bearer. -/
structure State where
  pending : Bool
  owner : Option Nat
  expires : Nat
  deriving DecidableEq

def redeem (s : State) (scope now : Nat) (enabled live tokenValid : Bool) : Option State :=
  if enabled && live && tokenValid && s.pending && s.owner.isNone && now < s.expires then
    some { s with pending := false, owner := some scope }
  else none

def mayUse (s : State) (scope now : Nat) (enabled live : Bool) : Bool :=
  decide (enabled = true ∧ live = true ∧ s.owner = some scope ∧ now < s.expires)

def mayDispatch (s : State) (scope now : Nat) (enabled live consent capacity : Bool) : Bool :=
  mayUse s scope now enabled live && consent && capacity

theorem grant_is_bound (s t : State) (scope now : Nat) (enabled live tokenValid : Bool)
    (h : redeem s scope now enabled live tokenValid = some t) :
    t.pending = false ∧ t.owner = some scope ∧ t.expires = s.expires := by
  unfold redeem at h
  split at h
  · cases h
    exact ⟨rfl, rfl, rfl⟩
  · contradiction

theorem spent_denied (s : State) (scope now : Nat) (enabled live tokenValid : Bool)
    (h : s.pending = false) : redeem s scope now enabled live tokenValid = none := by
  simp [redeem, h]

theorem cannot_transfer (s : State) (owner other now : Nat) (enabled live : Bool)
    (h : s.owner = some owner) (d : owner ≠ other) :
    mayUse s other now enabled live = false := by simp [mayUse, h, d]

theorem expired_denied (s : State) (scope now : Nat) (h : s.expires ≤ now) :
    mayUse s scope now true true = false := by simp [mayUse, Nat.not_lt.mpr h]

theorem retired_denied (s : State) (scope now : Nat) : mayUse s scope now true false = false := by
  simp [mayUse]

theorem dispatch_requires (s : State) (scope now : Nat) (enabled live consent capacity : Bool) :
    mayDispatch s scope now enabled live consent capacity = true ↔
    ((enabled = true ∧ live = true ∧ s.owner = some scope ∧ now < s.expires) ∧ consent = true) ∧ capacity = true := by
  simp [mayDispatch, mayUse, Bool.and_eq_true]

/-- A directly hosted development pilot is admitted only on a local-only transport. -/
def pilotTransport (boundLocal peerLocal addressLocal exactRoute : Bool) : Bool :=
  boundLocal && peerLocal && addressLocal && exactRoute

theorem pilot_requires_loopback (b p a r : Bool) :
    pilotTransport b p a r = true ↔ ((b = true ∧ p = true) ∧ a = true) ∧ r = true := by
  simp [pilotTransport, Bool.and_eq_true]

end Allow.AiWorkspaceTokens

namespace Allow.AiProviderPin

/-- The only provider model accepted at disclosure, dispatch and response. -/
def model : String := "gpt-6.2-sol"

def admits (disclosed requested returned : String) : Bool :=
  decide (disclosed = model ∧ requested = model ∧ returned = model)

theorem admits_iff (d q r : String) :
    admits d q r = true ↔ d = "gpt-6.2-sol" ∧ q = "gpt-6.2-sol" ∧ r = "gpt-6.2-sol" := by
  exact decide_eq_true_iff

/-- Tenths of a microdollar per token at the stated standard tariff, with 10% uplift. -/
theorem reservation_covers (i o : Nat) (hi : i ≤ 8192) (ho : o ≤ 2048) :
    (25 * i + 100 * o) * 11 ≤ 45056 * 100 ∧ 45056 ≤ 50000 := by omega

end Allow.AiProviderPin
