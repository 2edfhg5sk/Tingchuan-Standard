package btm.m.auraplayer.playback

import androidx.media3.datasource.*

/** A script address never travels via the normal account-aware player client. */
internal class ScriptRoutingSource(private val ordinary:DataSource, private val isolated:DataSource, private val heads:NextSlot<ScriptHead>): DataSource {
    private var current:DataSource=ordinary
    override fun addTransferListener(listener:TransferListener) { ordinary.addTransferListener(listener);isolated.addTransferListener(listener) }
    override fun open(spec:DataSpec):Long {
        current=if(spec.uri.scheme=="scriptmedia") isolated else ordinary
        if(current===isolated && spec.position==0L && spec.length==-1L && spec.httpMethod==DataSpec.HTTP_METHOD_GET &&
            spec.uri.fragment?.startsWith("input-")==true) {
            heads.take(spec.uri.toString())?.let { head ->
                current=head
                return head.total
            }
        }
        return current.open(spec)
    }
    override fun read(buffer:ByteArray,offset:Int,length:Int)=current.read(buffer,offset,length)
    override fun getUri()=current.uri
    override fun getResponseHeaders()=current.responseHeaders
    override fun close()=current.close()
}
