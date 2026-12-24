/-! `TextLogic.bands` reads a tall screenshot in overlapping parts, and `Lens.whole` drops text cut by an edge.
Here: a line shorter than the overlap is always kept whole by some part, whatever the sizes. -/

def first (step lap i : Nat) := i * step - lap                       -- maxOf(0, it - lap)
def last (h step lap i : Nat) := min h (i * step + step + lap) - 1   -- `until`, so one less

/-- `Lens.whole`, for a line from `t` to `b`. -/
def kept (h step lap i t b : Nat) : Prop :=
  (t > first step lap i + 3 ∨ first step lap i = 0) ∧ (b + 3 < last h step lap i ∨ last h step lap i ≥ h - 1)

theorem no_line_is_lost (h step lap t b : Nat) (hs : 0 < step) (hl : 3 < lap) (ht : t < b) (hb : b ≤ h) (small : b - t + 4 ≤ lap) :
    ∃ i, i * step < h ∧ first step lap i ≤ t ∧ b ≤ last h step lap i + 1 ∧ kept h step lap i t b := by
  refine ⟨t / step, ?_⟩
  have e := Nat.div_add_mod t step
  have m := Nat.mod_lt t hs
  rw [Nat.mul_comm] at e
  simp only [first, last, kept]
  generalize t / step * step = k at e ⊢
  omega
