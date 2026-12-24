package gy.gov.moh.nphrl.labplatform.privacyplantedround2.cap;

import gy.gov.moh.nphrl.labplatform.privacy.ShownCount;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * Planted case of {@code PrivacyArchitectureTest}'s type rule, code review round 2 of unit M4-C2, finding 1: a FINITE
 * answer with more bindings of one generic class than the walk expands. {@code Many} holds fifty safe {@code Box}
 * bindings and then {@code Box<RawSummary>}; the round 1 walk stopped at fifty and never saw the raw count. The walk
 * must report that it did not finish. {@code Fifty} (exactly fifty safe bindings) is the control. Never instantiated.
 */
public final class PlantedCap {

    private PlantedCap() {}

    record Box<T>(T value) {}

    record RawSummary(long count) {}

    record S01(ShownCount value) {}

    record S02(ShownCount value) {}

    record S03(ShownCount value) {}

    record S04(ShownCount value) {}

    record S05(ShownCount value) {}

    record S06(ShownCount value) {}

    record S07(ShownCount value) {}

    record S08(ShownCount value) {}

    record S09(ShownCount value) {}

    record S10(ShownCount value) {}

    record S11(ShownCount value) {}

    record S12(ShownCount value) {}

    record S13(ShownCount value) {}

    record S14(ShownCount value) {}

    record S15(ShownCount value) {}

    record S16(ShownCount value) {}

    record S17(ShownCount value) {}

    record S18(ShownCount value) {}

    record S19(ShownCount value) {}

    record S20(ShownCount value) {}

    record S21(ShownCount value) {}

    record S22(ShownCount value) {}

    record S23(ShownCount value) {}

    record S24(ShownCount value) {}

    record S25(ShownCount value) {}

    record S26(ShownCount value) {}

    record S27(ShownCount value) {}

    record S28(ShownCount value) {}

    record S29(ShownCount value) {}

    record S30(ShownCount value) {}

    record S31(ShownCount value) {}

    record S32(ShownCount value) {}

    record S33(ShownCount value) {}

    record S34(ShownCount value) {}

    record S35(ShownCount value) {}

    record S36(ShownCount value) {}

    record S37(ShownCount value) {}

    record S38(ShownCount value) {}

    record S39(ShownCount value) {}

    record S40(ShownCount value) {}

    record S41(ShownCount value) {}

    record S42(ShownCount value) {}

    record S43(ShownCount value) {}

    record S44(ShownCount value) {}

    record S45(ShownCount value) {}

    record S46(ShownCount value) {}

    record S47(ShownCount value) {}

    record S48(ShownCount value) {}

    record S49(ShownCount value) {}

    record S50(ShownCount value) {}

    /** Fifty safe bindings, then a raw count in the fifty-first. */
    record Many(
            Box<S01> s01,
            Box<S02> s02,
            Box<S03> s03,
            Box<S04> s04,
            Box<S05> s05,
            Box<S06> s06,
            Box<S07> s07,
            Box<S08> s08,
            Box<S09> s09,
            Box<S10> s10,
            Box<S11> s11,
            Box<S12> s12,
            Box<S13> s13,
            Box<S14> s14,
            Box<S15> s15,
            Box<S16> s16,
            Box<S17> s17,
            Box<S18> s18,
            Box<S19> s19,
            Box<S20> s20,
            Box<S21> s21,
            Box<S22> s22,
            Box<S23> s23,
            Box<S24> s24,
            Box<S25> s25,
            Box<S26> s26,
            Box<S27> s27,
            Box<S28> s28,
            Box<S29> s29,
            Box<S30> s30,
            Box<S31> s31,
            Box<S32> s32,
            Box<S33> s33,
            Box<S34> s34,
            Box<S35> s35,
            Box<S36> s36,
            Box<S37> s37,
            Box<S38> s38,
            Box<S39> s39,
            Box<S40> s40,
            Box<S41> s41,
            Box<S42> s42,
            Box<S43> s43,
            Box<S44> s44,
            Box<S45> s45,
            Box<S46> s46,
            Box<S47> s47,
            Box<S48> s48,
            Box<S49> s49,
            Box<S50> s50,
            Box<RawSummary> last) {}

    /** Exactly fifty safe bindings: the control. */
    record Fifty(
            Box<S01> s01,
            Box<S02> s02,
            Box<S03> s03,
            Box<S04> s04,
            Box<S05> s05,
            Box<S06> s06,
            Box<S07> s07,
            Box<S08> s08,
            Box<S09> s09,
            Box<S10> s10,
            Box<S11> s11,
            Box<S12> s12,
            Box<S13> s13,
            Box<S14> s14,
            Box<S15> s15,
            Box<S16> s16,
            Box<S17> s17,
            Box<S18> s18,
            Box<S19> s19,
            Box<S20> s20,
            Box<S21> s21,
            Box<S22> s22,
            Box<S23> s23,
            Box<S24> s24,
            Box<S25> s25,
            Box<S26> s26,
            Box<S27> s27,
            Box<S28> s28,
            Box<S29> s29,
            Box<S30> s30,
            Box<S31> s31,
            Box<S32> s32,
            Box<S33> s33,
            Box<S34> s34,
            Box<S35> s35,
            Box<S36> s36,
            Box<S37> s37,
            Box<S38> s38,
            Box<S39> s39,
            Box<S40> s40,
            Box<S41> s41,
            Box<S42> s42,
            Box<S43> s43,
            Box<S44> s44,
            Box<S45> s45,
            Box<S46> s46,
            Box<S47> s47,
            Box<S48> s48,
            Box<S49> s49,
            Box<S50> s50) {}

    /** The violation's handler. */
    public static final class ManyController {

        private ManyController() {}

        @GetMapping("/cap/many")
        Many many() {
            return null;
        }
    }

    /** The control's handler. */
    public static final class FiftyController {

        private FiftyController() {}

        @GetMapping("/cap/fifty")
        Fifty fifty() {
            return null;
        }
    }
}
