package com.safeloop.app
import org.junit.Assert.*
import org.junit.Test
class MotionDetectorTest {
 @Test fun legacyBaselineRequiresThreeGAndSubsequentStillness() {
  fun alerts(impact:Double,afterImpact:Double):Int {
   val detector=MotionDetector()
   detector.sample(0,impact,0.0,0.0)
   return (20L..10000L step 20).count{detector.sample(it,afterImpact,0.0,0.0)}
  }
  assertEquals(0,alerts(26.0,0.0))
  assertEquals(1,alerts(32.0,0.0))
  assertEquals(0,alerts(32.0,5.0))
 }
 @Test fun stillnessAloneDoesNotAlert(){val d=MotionDetector();for(t in 0L..10000L step 20)assertFalse(d.sample(t,0.0,0.0,0.0))}
 @Test fun impactThenStillnessAlertsOnce(){val d=MotionDetector();assertFalse(d.sample(0,32.0,0.0,0.0));var alerts=0;for(t in 20L..15000L step 20)if(d.sample(t,0.1,0.0,0.0))alerts++;assertEquals(1,alerts)}
 @Test fun continuousMovementDoesNotAlert(){val d=MotionDetector();d.sample(0,32.0,0.0,0.0);for(t in 20L..10000L step 20)assertFalse(d.sample(t,5.0,0.0,0.0))}
 @Test fun stillnessIsJudgedAboutThreeSecondsAfterImpact(){
  val d=MotionDetector();d.sample(0,32.0,0.0,0.0)
  val first=(20L..15000L step 20).first{d.sample(it,0.1,0.0,0.0)}
  assertTrue("$first",first in 3000L..3100L)
 }
 @Test fun secondDropIsIgnoredForTwentySecondsThenDetected(){
  val d=MotionDetector()
  fun drop(start:Long):Boolean{d.sample(start,32.0,0.0,0.0);return (start+20..start+5000 step 20).any{d.sample(it,0.1,0.0,0.0)}}
  assertTrue(drop(0))
  assertFalse(drop(5020))
  assertTrue(drop(23100))
 }
 @Test fun safeAnswerAllowsDetectionAgainAfterFiveSeconds(){
  fun drop(d:MotionDetector,start:Long):Boolean{d.sample(start,32.0,0.0,0.0);return (start+20..start+5000 step 20).any{d.sample(it,0.1,0.0,0.0)}}
  val answered=MotionDetector();val waiting=MotionDetector()
  assertTrue(drop(answered,0));assertTrue(drop(waiting,0))
  answered.answeredSafe()                       // 감지 약 3초 뒤 "괜찮아" → 약 8초부터 다시 감지
  assertFalse(drop(answered,5020))              // 답한 직후 폰을 집어 드는 충격은 거른다
  assertTrue(drop(answered,10100))              // 5초가 지나면 다시 감지한다
  assertFalse(drop(waiting,10100))              // 답하지 않았으면 20초 대기가 그대로다
 }
 @Test fun safeAnswerNeverExtendsTheWait(){
  val d=MotionDetector()
  d.sample(0,32.0,0.0,0.0);(20L..3100L step 20).any{d.sample(it,0.1,0.0,0.0)}
  for(t in 3120L..30000L step 20)d.sample(t,0.1,0.0,0.0)  // 20초 대기가 이미 끝난 뒤
  d.answeredSafe()
  d.sample(30020,32.0,0.0,0.0)
  assertTrue((30040L..35000L step 20).any{d.sample(it,0.1,0.0,0.0)})
 }
 @Test fun samplesDeliveredInTheSameMillisecondKeepTheCandidate(){
  // 폰은 센서 값을 몇 개씩 묶어 보내기도 한다. 같은 시각 값 때문에 관찰 중인 충격이 지워지면 안 된다.
  val d=MotionDetector();d.sample(0,32.0,0.0,0.0);var alerts=0
  for(t in 20L..15000L step 20){if(d.sample(t,0.1,0.0,0.0))alerts++;if(d.sample(t,0.1,0.0,0.0))alerts++}
  assertEquals(1,alerts)
 }
 @Test fun sensorGapInvalidatesCandidate(){val d=MotionDetector();d.sample(0,32.0,0.0,0.0);for(t in 7000L..15000L step 20)assertFalse(d.sample(t,0.0,0.0,0.0))}
}
