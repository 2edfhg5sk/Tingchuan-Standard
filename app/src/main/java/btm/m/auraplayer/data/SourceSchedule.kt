// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

/** Pure priority list. A fingerprint cannot add a source or grant any permission. */
internal class SourceSchedule private constructor(private val rules:Map<String,List<String>>) {
    val count get()=rules.size
    private fun lane(platform:String,save:Boolean)=platform+if(save) ".save" else ".play"
    fun listed(platform:String,save:Boolean,id:String):Boolean =
        rules[lane(platform,save)]?.contains(id)==true
    fun covers(platform:String,save:Boolean)=!rules[lane(platform,save)].isNullOrEmpty()
    fun overlay(custom:SourceSchedule?)=if(custom==null) this else SourceSchedule(rules+custom.rules)
    fun matchCount(installed:Set<String>)=rules.values.flatten().toSet().count { it in installed }
    fun <T> order(platform:String,save:Boolean,rows:List<T>,cooling:Set<String> = emptySet(),key:(T)->String):List<T> {
        val rule=rules[lane(platform,save)] ?: return rows
        if(rows.size<2)return rows
        val ranks=rule.withIndex().associate { it.value to it.index }
        return rows.sortedBy {
            val id=key(it)
            val index=ranks[id] ?: return@sortedBy Int.MAX_VALUE
            if(id in cooling) index+rule.size else index
        }
    }
    fun encode()=rules.entries.joinToString("\n",prefix=HEADER+"\n") { it.key+"="+it.value.joinToString(",").ifEmpty { "auto" } }
    override fun equals(other:Any?)=other is SourceSchedule && other.rules==rules
    override fun hashCode()=rules.hashCode()

    companion object {
        const val LIMIT=128*1024
        private const val HEADER="tingchuan-schedule-v1"
        private val lanePattern=Regex("(qq|netease|kugou|kuwo|bodian|qishui)\\.(play|save)")
        private val digest=Regex("[0-9a-f]{64}")
        fun read(input:java.io.InputStream):SourceSchedule {
            val data=ByteArray(LIMIT+1)
            var used=0
            while(used<data.size){
                val n=input.read(data,used,data.size-used)
                if(n<0)break
                require(n>0)
                used+=n
            }
            require(used in 1..LIMIT)
            return parse(data.decodeToString(0,used,throwOnInvalidSequence=true))
        }
        fun parse(text:String):SourceSchedule {
            require(text.length<=LIMIT && text.toByteArray().size<=LIMIT)
            val lines=text.removePrefix("\uFEFF").lineSequence().iterator()
            require(lines.hasNext() && lines.next()==HEADER)
            val rules=linkedMapOf<String,List<String>>()
            for(line in lines){
                if(line.isBlank())continue
                val name=line.substringBefore('=')
                require(lanePattern.matches(name) && name !in rules)
                val value=line.substringAfter('=',"")
                val ids=if(value=="auto")emptyList() else value.split(',')
                require(ids.all(digest::matches) && ids.distinct().size==ids.size)
                rules[name]=ids
            }
            require(rules.isNotEmpty())
            return SourceSchedule(rules)
        }
    }
}
