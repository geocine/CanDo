/-! How numbers are said, and whether `TextLogic.spelled` reads them back. `*Old` is the code as shipped in 1.4.1. -/

namespace Zh
/-- One character of a Chinese number. -/
inductive C | d (n : Nat) | shi | bai | qian | wan deriving DecidableEq, Repr
open C

/-- The Kotlin loop in `spelled`, 1.4.1. -/
def runOld : List C → Nat → Nat → Nat → Nat
  | [], t, p, n => t + p + n
  | d k :: r, t, p, _ => runOld r t p k
  | shi :: r, t, p, n => runOld r t (p + max n 1 * 10) 0
  | bai :: r, t, p, n => runOld r t (p + max n 1 * 100) 0
  | qian :: r, t, p, n => runOld r t (p + max n 1 * 1000) 0
  | wan :: r, t, p, n => runOld r (t + (p + n) * 10000) 0 0
def readOld (s : List C) := runOld s 0 0 0

/-- The loop now: `u` is what a last bare digit is worth. -/
def run : List C → Nat → Nat → Nat → Nat → Nat
  | [], t, p, n, u => t + p + n * u
  | d k :: r, t, p, _, u => run r t p k (if k = 0 then 1 else u)
  | shi :: r, t, p, n, _ => run r t (p + max n 1 * 10) 0 1
  | bai :: r, t, p, n, _ => run r t (p + max n 1 * 100) 0 10
  | qian :: r, t, p, n, _ => run r t (p + max n 1 * 1000) 0 100
  | wan :: r, t, p, n, _ => run r (t + (p + n) * 10000) 0 0 1000
def read (s : List C) := run s 0 0 0 1

/-- Written form below 10000: 105 is 一百零五, 110 is 一百一十, 15 is 十五. -/
def small (n : Nat) (lead : Bool) : List C := Id.run do
  let ds := [(n / 1000, [qian]), (n / 100 % 10, [bai]), (n / 10 % 10, [shi]), (n % 10, [])]
  let mut out : List C := []
  let mut gap := false
  for (k, u) in ds do
    if k = 0 then gap := !out.isEmpty || gap
    else
      if gap && !out.isEmpty then out := out ++ [d 0]
      gap := false
      out := out ++ (if k = 1 && u = [shi] && out.isEmpty && lead then [] else [d k]) ++ u
  return out

def formal (n : Nat) : List C :=
  if n < 10000 then small n true
  else small (n / 10000) true ++ [wan] ++
    (if n % 10000 = 0 then [] else (if n % 10000 < 1000 then [d 0] else []) ++ small (n % 10000) false)

/-- What people say aloud: the last unit is dropped, so 120 is 一百二 and 35000 is 三万五. -/
def spoken (n : Nat) : Option (List C) :=
  let drop := match (formal n).reverse with
    | bai :: r@(d _ :: qian :: _) | qian :: r@(d _ :: wan :: _) | shi :: r@(d _ :: bai :: _) => some r.reverse
    | _ => none
  drop

def bad (say : Nat → Option (List C)) (read : List C → Nat) (upTo : Nat) : List Nat :=
  (List.range upTo).filter fun n => n > 0 && match say n with | some s => read s != n | none => false
end Zh

namespace En
def ones := #["zero","one","two","three","four","five","six","seven","eight","nine","ten","eleven","twelve","thirteen","fourteen","fifteen","sixteen","seventeen","eighteen","nineteen"]
def tens := #["","","twenty","thirty","forty","fifty","sixty","seventy","eighty","ninety"]
def below100 (n : Nat) : List String := if n < 20 then [ones[n]!] else tens[n/10]! :: (if n % 10 = 0 then [] else [ones[n%10]!])
def below1000 (n : Nat) (and_ : Bool) : List String :=
  if n < 100 then below100 n else [ones[n/100]!, "hundred"] ++ (if n % 100 = 0 then [] else (if and_ then ["and"] else []) ++ below100 (n % 100))
def say (n : Nat) (and_ : Bool) : List String :=
  if n < 1000 then below1000 n and_ else below1000 (n/1000) and_ ++ ["thousand"] ++ (if n % 1000 = 0 then [] else (if and_ && n % 1000 < 100 then ["and"] else []) ++ below1000 (n % 1000) and_)

structure S where
  out : List Nat := []
  thousands : Nat := 0
  now : Option Nat := none
def S.flush (s : S) : S := if s.thousands > 0 || s.now.isSome then { out := s.out ++ [s.thousands + s.now.getD 0] } else s
def value (w : String) : Option Nat := match ones.findIdx? (· == w) with
  | some i => some i
  | none => (tens.findIdx? (· == w)).map (· * 10)
def step (s : S) (w : String) : S :=
  if w == "hundred" && s.now.any (· > 0) then { s with now := s.now.map (· * 100) }
  else if w == "thousand" && s.now.any (· > 0) then { s with thousands := s.now.getD 0 * 1000, now := none }
  else match value w with
  | none => s
  | some v => match s.now with
    | none => { s with now := some v }
    | some n => if (n ≥ 100 && n % 100 = 0) || (n % 100 ≥ 20 && n % 10 = 0 && 1 ≤ v && v ≤ 9) then { s with now := some (n + v) }
                else { s.flush with now := some v }
def read (ws : List String) : List Nat := (ws.foldl step {}).flush.out
end En


/-! ## Checked for every amount below 100,000. `native_decide` trusts Lean's compiler as well as its kernel. -/

theorem zh_written : Zh.bad (some ∘ Zh.formal) Zh.read 100000 = [] := by native_decide
theorem zh_spoken : Zh.bad Zh.spoken Zh.read 100000 = [] := by native_decide
theorem en_said : ((List.range 100000).all fun n => n == 0 || (En.read (En.say n true) == [n] && En.read (En.say n false) == [n])) = true := by native_decide
/-- The bug this found: 一百二 (120) was read as 102. -/
theorem old_was_wrong : Zh.readOld [.d 1, .bai, .d 2] = 102 := by decide

/-! ## The model against the app: `spelled.tsv` is written by the Kotlin test `numbersForLean`. -/

def zhOf (s : String) : Option (List Zh.C) := s.toList.mapM fun c => match c with
  | '零' => some (.d 0) | '一' => some (.d 1) | '二' => some (.d 2) | '五' => some (.d 5)
  | '十' => some .shi | '百' => some .bai | '千' => some .qian | '万' => some .wan | _ => none

def model (s : String) : Option String := do
  let z ← zhOf s
  if s == "一" || z.all (· matches .bai | .qian | .wan) then return s
  if z.all (· matches .d _) then return String.join (z.map fun | .d k => toString k | _ => "")
  return toString (Zh.read z)

def modelEn (s : String) : Option String := do
  let w := s.splitOn " "
  -- The regex takes a phrase that starts and ends with number words; "and" only joins two of them.
  guard (w.head! ∉ ["and", "hundred", "thousand"] && w.getLast! != "and" && !(w.zip w.tail).contains ("and", "and"))
  let r := En.read w
  return if r == [1] then s else " ".intercalate (r.map toString)

def main (args : List String) : IO UInt32 := do
  let rows := (← IO.FS.readFile args.head!).splitOn "\n"
  let mut same := 0
  let mut off := 0
  for row in rows do
    let [a, b] := row.splitOn "\t" | continue
    if let some m := model a <|> modelEn a then
      if m == b then same := same + 1 else
        off := off + 1
        if off ≤ 10 then IO.println s!"{a}: app {b}, model {m}"
  IO.println s!"{same} the same, {off} different"
  return if off == 0 && same > 0 then 0 else 1
