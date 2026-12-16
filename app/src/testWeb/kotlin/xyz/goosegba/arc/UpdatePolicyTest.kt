// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc

import org.junit.Assert.*
import org.junit.Test

class UpdatePolicyTest {
    private val local=PackageIdentity(OFFICIAL_ID,6L,"1.0.5",G2_SHA256)
    private val release=ReleaseInfo(7,"1.0.6",6_000_001L,1234567890L,sha256="5".repeat(64),signer=G2_SHA256)
    private val target=local.copy(code=7L,name="1.0.6")
    private fun valid(info:PackageIdentity=target,installed:PackageIdentity=local,
                      entry:ReleaseInfo=release,length:Long=release.size,hash:String=release.sha256) =
        entry.accepts(installed,info,length,hash)

    @Test fun correctUpgrade()=assertTrue(valid())
    @Test fun rejectsOtherSignerOrPackage() {
        for (wrong in listOf(target.copy(signer=null),target.copy(signer="b".repeat(64)),target.copy(id="test.abc"))) {
            assertFalse(valid(wrong))
            assertFalse(valid(installed=wrong.copy(code=6)))
        }
        assertFalse(valid(entry=release.copy(signer="c".repeat(64))))
    }
    @Test fun downgradeAndCompatibility() {
        assertFalse(valid(installed=target))
        assertFalse(valid(installed=target.copy(code=8)))
        assertFalse(valid(entry=release.copy(minimum=7)))
        assertFalse(valid(info=target.copy(name="1.0.7")))
        assertFalse(valid(info=target.copy(code=8)))
    }
    @Test fun badPayload() {
        assertFalse(valid(length=release.size-1))
        assertFalse(valid(length=release.size+1))
        assertFalse(valid(hash="0".repeat(64)))
        assertFalse(valid(entry=release.copy(size=MAX_UPDATE_BYTES+1),length=MAX_UPDATE_BYTES+1))
        assertFalse(release.sameBinary(release.copy(sha256="6".repeat(64))))
    }
    @Test fun rangeStrictlyDescribesPart() {
        val tag="\""+release.sha256+"\""
        fun tail(status:Int=206,start:Long=5_000_000L,size:Long=1_000_001L,encoding:String?=null,
                 etag:String?=tag,hash:String?=release.sha256) =
            release.acceptsResponse(status,start,size,"bytes 5000000-6000000/6000001",encoding,etag,hash)
        assertTrue(tail())
        assertFalse(tail(status=200))
        assertFalse(tail(start=4999999L))
        assertFalse(tail(size=1_000_000))
        assertFalse(tail(encoding="gzip"))
        assertFalse(tail(etag=null))
        assertFalse(tail(hash="0".repeat(64)))
        assertTrue(release.acceptsResponse(206,0,4194304,"bytes 0-4194303/6000001",null,tag,release.sha256))
    }
    @Test fun dailyReminder() {
        assertTrue(allowAutomaticCheck(true,1,86400001))
        assertFalse(allowAutomaticCheck(true,1,86400000))
        assertFalse(allowAutomaticCheck(false,0,86400001))
        val state=UpdateState(UpdateStage.AVAILABLE,release)
        assertTrue(state.notify(6))
        assertFalse(state.notify(7))
        assertFalse(state.copy(later=true).notify(6))
        assertFalse(state.copy(options=UpdateOptions(remind=false)).notify(6))
        assertFalse(state.copy(stage=UpdateStage.INVALID).notify(6))
        assertEquals(3L,state.copy(done=1,rate=2_000_000).remainingSeconds)
        assertNull(state.remainingSeconds)
    }
    @Test fun requestBinding() {
        val dev="1".repeat(64)
        val id="2".repeat(64)
        val rnd="x".repeat(32)
        val proof=updateProof(TICKET,dev,id,99,rnd,6,release).decodeToString()
        assertEquals("com.gooseyarc.emulator/web/update/v1\nPOST\n/api/store/update/ticket\n$dev\n$id\n99\n$rnd\n6\n7\n"+release.sha256,proof)
        assertNotEquals(proof,updateProof(ENROLL,dev,id,99,rnd,6,null).decodeToString())
        assertTrue(runCatching { updateProof(ENROLL,dev,id,99,rnd,6,release) }.isFailure)
        assertTrue(runCatching { updateProof(TICKET,dev,id,99,rnd+"\n",6,release) }.isFailure)
    }
}
