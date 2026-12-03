package com.safeloop.app
import kotlin.math.sqrt
/**
 * Linear acceleration in m/s². Experimental thresholds, not a diagnosis.
 * 기준값은 앱에서 늘 기본값을 쓴다. 바꿔 넣는 것은 공개 데이터 재생 평가(기준 비교)에서만 한다.
 */
class MotionDetector(private val impactG:Double=3.0,private val highRiskImpactG:Double=2.5,private val stillRatio:Double=0.7) {
 companion object {
  /** 충격 뒤 움직임이 거의 없는지 지켜보는 시간 */
  const val WATCH_MS=3000L
  /** 센서 값이 빠져도 이만큼은 실제로 지켜봐야 판단한다. 지켜보는 시간의 약 70% */
  const val MIN_OBSERVED_MS=2000L
  /** 한 번 감지한 뒤 다시 감지하지 않는 시간. 넘어질 때 폰이 튀며 생기는 충격으로 호출이 겹치지 않게 한다. */
  const val COOLDOWN_MS=20000L
  /** 본인이 괜찮다고 답한 뒤 다시 감지하기까지의 시간. 폰을 다시 집어 드는 충격만 거른다. 실기기 확인 전 가정값. */
  const val ANSWER_GAP_MS=5000L
 }
 private var impactAt:Long?=null
 var lastDetectedPeakG:Double=0.0;private set
 /** 마지막으로 관찰을 마친 충격의 시각(센서 ms). 감지되지 않은 충격도 기록 모드에서 남기려고 항상 바꾼다. */
 var lastImpactAt:Long=0;private set
 private var intervalPeak=0.0
 private var lastAt:Long?=null
 private var cooldownUntil=0L
 private var observedMs=0L
 private var stillMs=0L
 /** 충격 뒤 움직임을 지켜보는 중이면 true. 폰 시험 기록용 */
 val tracking get()=impactAt!=null
 /** 마지막으로 끝난 관찰 결과. 폰 시험 기록용 */
 var lastWindow:String?=null;private set
 /** 본인이 "괜찮아"라고 답했다. 남은 대기를 줄여 ANSWER_GAP_MS 뒤부터 다시 감지한다. 대기가 이미 끝났으면 바꾸지 않는다. */
 fun answeredSafe(){val last=lastAt?:return;cooldownUntil=minOf(cooldownUntil,last+ANSWER_GAP_MS)}
 fun sample(at:Long,x:Double,y:Double,z:Double,highRisk:Boolean=false):Boolean {
  if(!x.isFinite()||!y.isFinite()||!z.isFinite())return false
  val previous=lastAt
  // 같은 시각에 묶여 온 값은 건너뛴다. 관찰 중인 충격을 지우면 감지를 놓친다.
  if(previous!=null&&at<=previous)return false
  lastAt=at
  if(previous!=null&&at-previous>1000){impactAt=null;observedMs=0;stillMs=0}
  if(at<cooldownUntil)return false
  val a=sqrt(x*x+y*y+z*z)
  if(impactAt==null){if(a>=9.81*(if(highRisk)highRiskImpactG else impactG)){impactAt=at;intervalPeak=a;observedMs=0;stillMs=0};return false}
  intervalPeak=maxOf(intervalPeak,a)
  val dt=if(previous==null)0L else (at-previous).coerceIn(0,200)
  observedMs+=dt;if(a<1.5)stillMs+=dt
  if(at-impactAt!!<WATCH_MS)return false
  val impact=impactAt!!
  impactAt=null;lastImpactAt=impact
  val suspected=observedMs>=MIN_OBSERVED_MS&&stillMs.toDouble()/observedMs>=stillRatio
  lastWindow="window observed=${observedMs}ms still=${stillMs}ms peak=%.1fG detected=$suspected".format(java.util.Locale.ROOT,intervalPeak/9.80665)
  if(suspected){cooldownUntil=at+COOLDOWN_MS;lastDetectedPeakG=intervalPeak/9.80665}
  return suspected
 }
}
