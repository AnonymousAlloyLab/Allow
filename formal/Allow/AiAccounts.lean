import Allow.AiSystemIntegration

/- Abstract account policy. Server lookups supply live workspace and session IDs, fresh
   IDs on sign-in, the account's shared usage and the job's current document binding.
   Credential checks, UTC time in seconds, atomic persistence and runtime refinement
   remain assumptions. No provider outcome can undo a committed reservation. -/
namespace Allow.AiAccounts
open Allow.AiSystemIntegration

inductive Method where
  | off | privateLaunch | workspacePass | account

structure Authority where
  privateBearer : Bool
  workspace : Option Nat
  validPass : Bool
  session : Option Nat
  expires : Nat

inductive Check where
  | register (freshName validAnswer : Bool)
  | login (known validPassword : Bool)

def verified : Check → Bool
  | .register fresh answer => fresh && answer
  | .login known password => known && password

def signIn (a : Authority) (check : Check) (id now : Nat) : Option Authority :=
  if a.workspace.isSome && verified check then
    some { a with session := some id, expires := now + 43200 }
  else none

def revoke (a : Authority) : Authority := { a with session := none }

def mayUse (m : Method) (a : Authority) (b : Binding) (now : Nat) : Bool :=
  match m with
  | .off => false
  | .privateLaunch => a.privateBearer
  | .workspacePass => a.workspace == some b.owner && a.validPass
  | .account => decide (a.workspace = some b.owner ∧ a.session = some b.session ∧ now < a.expires)

theorem registration_requires (fresh answer : Bool) :
    verified (.register fresh answer) = true ↔ fresh = true ∧ answer = true := by simp [verified]

theorem login_requires (known password : Bool) :
    verified (.login known password) = true ↔ known = true ∧ password = true := by simp [verified]

theorem sign_in_preserves_workspace (a t : Authority) (check : Check) (id now : Nat)
    (h : signIn a check id now = some t) :
    a.workspace.isSome = true ∧ verified check = true ∧ t.workspace = a.workspace ∧
    t.session = some id ∧ t.expires = now + 43200 := by
  unfold signIn at h
  split at h
  · rename_i ok
    cases h
    simp only [Bool.and_eq_true] at ok
    exact ⟨ok.1, ok.2, rfl, rfl, rfl⟩
  · contradiction

theorem independent_methods (a : Authority) (b : Binding) (now : Nat) :
    mayUse .off a b now = false ∧ mayUse .privateLaunch a b now = a.privateBearer ∧
    (mayUse .workspacePass a b now = true ↔ a.workspace = some b.owner ∧ a.validPass = true) := by
  simp [mayUse]

theorem account_requires (a : Authority) (b : Binding) (now : Nat) :
    mayUse .account a b now = true ↔
    a.workspace = some b.owner ∧ a.session = some b.session ∧ now < a.expires := decide_eq_true_iff

theorem revoked_denied (a : Authority) (b : Binding) (now : Nat) :
    mayUse .account (revoke a) b now = false := by simp [mayUse, revoke]

/-- The same counter is used for every workspace and session of one account. -/
structure Usage where
  utcDay : Nat
  used : Nat
  deriving DecidableEq

def today (u : Usage) (now : Nat) : Nat := if now / 86400 = u.utcDay then u.used else 0

/-- Commit once on exact consent, before provider success or failure is known. -/
def claim (a : Authority) (j : Job) (c : Consent) (current : Binding) (u : Usage)
    (now limit : Nat) : Option (Job × Usage) :=
  if mayUse .account a j.binding now && mayDispatch j c current now &&
      decide (u.utcDay ≤ now / 86400 ∧ today u now < limit) then
    some ({ j with consumed := true }, ⟨now / 86400, today u now + 1⟩)
  else none

theorem claim_requires (a : Authority) (j : Job) (c : Consent) (b : Binding) (u : Usage) (n l : Nat) :
    (claim a j c b u n l).isSome = true ↔
    (mayUse .account a j.binding n = true ∧ mayDispatch j c b n = true) ∧
    (u.utcDay ≤ n / 86400 ∧ today u n < l) := by
  simp [claim, Bool.and_eq_true]

theorem exact_consent (a : Authority) (j : Job) (c : Consent) (b : Binding) (u : Usage) (n l : Nat)
    (h : (claim a j c b u n l).isSome = true) :
    c.binding = j.binding ∧ c.attempt = j.attempt ∧ c.payloadHash = j.payloadHash ∧
    c.terms = j.terms ∧ j.attempt < 2 := by
  have dispatch := ((claim_requires a j c b u n l).mp h).1.2
  simp only [mayDispatch, Bool.and_eq_true, beq_iff_eq, decide_eq_true_eq] at dispatch
  obtain ⟨⟨⟨⟨⟨_, bound⟩, attempt⟩, payload⟩, terms⟩, _, limit⟩ := dispatch
  exact ⟨bound, attempt, payload, terms, limit⟩

theorem charged_once (a : Authority) (j k : Job) (c : Consent) (b : Binding) (u v : Usage) (n l : Nat)
    (h : claim a j c b u n l = some (k, v)) :
    v.utcDay = n / 86400 ∧ v.used = today u n + 1 ∧ v.used ≤ l ∧
    ∀ a' c' b' u' n' l', claim a' k c' b' u' n' l' = none := by
  have room := ((claim_requires a j c b u n l).mp (by simp [h])).2.2
  unfold claim at h
  split at h
  · cases h
    refine ⟨rfl, rfl, room, ?_⟩
    intros
    simp [claim, mayDispatch]
  · contradiction

theorem repair_needs_consent (a : Authority) (j : Job) (c : Consent) (b : Binding) (u : Usage)
    (n l payload : Nat) (h : c.attempt = j.attempt) :
    claim a (repair j payload) c b u n l = none := by
  simp [claim, repair_needs_new_attempt j c b n payload h]

theorem next_day_resets (u : Usage) (n : Nat) (h : u.utcDay < n / 86400) :
    today u n = 0 := by simp [today, Nat.ne_of_gt h]

end Allow.AiAccounts
