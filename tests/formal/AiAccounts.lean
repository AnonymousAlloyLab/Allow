import Allow.AiAccounts
import Lean.Util.CollectAxioms
import Lean.Elab.Command

open Allow.AiAccounts Allow.AiSystemIntegration

example (fresh answer : Bool) :
    verified (.register fresh answer) = true ↔ fresh = true ∧ answer = true :=
  registration_requires fresh answer

example (known password : Bool) :
    verified (.login known password) = true ↔ known = true ∧ password = true :=
  login_requires known password

example (a t : Authority) (check : Check) (id n : Nat) (h : signIn a check id n = some t) :
    a.workspace.isSome = true ∧ verified check = true ∧ t.workspace = a.workspace ∧
    t.session = some id ∧ t.expires = n + 43200 :=
  sign_in_preserves_workspace a t check id n h

example (a : Authority) (b : Binding) (n : Nat) :
    mayUse .off a b n = false ∧ mayUse .privateLaunch a b n = a.privateBearer ∧
    (mayUse .workspacePass a b n = true ↔ a.workspace = some b.owner ∧ a.validPass = true) :=
  independent_methods a b n

example (a : Authority) (b : Binding) (n : Nat) :
    mayUse .account a b n = true ↔
    a.workspace = some b.owner ∧ a.session = some b.session ∧ n < a.expires :=
  account_requires a b n

example (a : Authority) (b : Binding) (n : Nat) :
    mayUse .account (revoke a) b n = false := revoked_denied a b n

example (a : Authority) (j : Job) (c : Consent) (b : Binding) (u : Usage) (n l : Nat) :
    (claim a j c b u n l).isSome = true ↔
    (mayUse .account a j.binding n = true ∧ mayDispatch j c b n = true) ∧
    (u.utcDay ≤ n / 86400 ∧ today u n < l) :=
  claim_requires a j c b u n l

example (a : Authority) (j : Job) (c : Consent) (b : Binding) (u : Usage) (n l : Nat)
    (h : (claim a j c b u n l).isSome = true) :
    c.binding = j.binding ∧ c.attempt = j.attempt ∧ c.payloadHash = j.payloadHash ∧
    c.terms = j.terms ∧ j.attempt < 2 :=
  exact_consent a j c b u n l h

example (a : Authority) (j k : Job) (c : Consent) (b : Binding) (u v : Usage) (n l : Nat)
    (h : claim a j c b u n l = some (k, v)) :
    v.utcDay = n / 86400 ∧ v.used = today u n + 1 ∧ v.used ≤ l ∧
    ∀ a' c' b' u' n' l', claim a' k c' b' u' n' l' = none :=
  charged_once a j k c b u v n l h

example (a : Authority) (j : Job) (c : Consent) (b : Binding) (u : Usage) (n l p : Nat)
    (h : c.attempt = j.attempt) :
    claim a (repair j p) c b u n l = none :=
  repair_needs_consent a j c b u n l p h

example (u : Usage) (n : Nat) (h : u.utcDay < n / 86400) : today u n = 0 :=
  next_day_resets u n h

-- The first send still counts when the provider fails. A repair consumes a second send.
private def active : Authority := ⟨false, some binding.owner, false, some binding.session, 43200⟩
private def retryJob := repair job 12
private def retryConsent : Consent := ⟨binding, 1, 12, consent.terms⟩
example : claim active job consent binding ⟨0,0⟩ 1 2 = some ({job with consumed := true}, ⟨0,1⟩) := by decide
example : claim active retryJob retryConsent binding ⟨0,1⟩ 2 2 =
    some ({retryJob with consumed := true}, ⟨0,2⟩) := by decide
example : claim active retryJob retryConsent binding ⟨0,1⟩ 2 1 = none := by decide
example : claim active job consent binding ⟨1,0⟩ 1 2 = none := by decide
example : claim {active with session := some 90} job consent binding ⟨0,0⟩ 1 2 = none := by decide
example : claim {active with workspace := none} job consent binding ⟨0,0⟩ 1 2 = none := by decide
example : mayUse .account active binding 43200 = false := by decide

run_cmd do
  let allowed := #[``propext, ``Quot.sound, ``Classical.choice]
  for theoremName in #[``registration_requires, ``login_requires, ``sign_in_preserves_workspace,
      ``independent_methods, ``account_requires, ``revoked_denied, ``claim_requires, ``exact_consent,
      ``charged_once, ``repair_needs_consent, ``next_day_resets] do
    for dependency in ← Lean.collectAxioms theoremName do
      unless allowed.contains dependency do
        throwError "{theoremName} depends on unapproved axiom {dependency}"
