package dev.voxvargr.automation;

import org.json.JSONArray;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;

/** Bounded text-only OpenAI compatibility; model output never chooses authority or destinations. */
final class PlusAiProtocol {
    static final int MAX_BODY = 128 * 1024;
    static final class Failure extends Exception {
        final int status;
        final String code;
        Failure(int status, String code, String message) { super(message); this.status=status; this.code=code; }
    }
    static final class Request {
        final String model, id;
        final JSONObject nativeRequest;
        final boolean stream;
        final java.util.concurrent.atomic.AtomicBoolean cancelled=new java.util.concurrent.atomic.AtomicBoolean();
        final long created = System.currentTimeMillis()/1000;
        Request(String model, JSONObject nativeRequest, boolean stream) {
            this.model=model;this.nativeRequest=nativeRequest;this.stream=stream;
            id="chatcmpl-vox-"+UUID.randomUUID();
        }
    }
    static JSONObject decode(byte[] bytes)throws Exception{
        String text=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        boolean quoted=false,escaped=false;int depth=0;
        for(int i=0;i<text.length();i++){
            char c=text.charAt(i);
            if(quoted){if(escaped)escaped=false;else if(c=='\\')escaped=true;else if(c=='"')quoted=false;}
            else if(c=='"')quoted=true;
            else if(c=='{'||c=='['){if(++depth>24)throw new Failure(400,"invalid_json","JSON nesting is too deep.");}
            else if(c=='}'||c==']')depth--;
        }
        return new JSONObject(text);
    }
    static Request parse(JSONObject body, String selected) throws Exception {
        if(selected==null || selected.isEmpty())throw new Failure(503,"model_not_selected","Choose an installed model in Vox first.");
        if(!selected.equals(body.optString("model")))throw new Failure(404,"model_not_available","Use the exact model ID returned by /v1/models.");
        for(String field:new String[]{"tools","functions","tool_choice","function_call","audio","response_format","stop","logprobs","logit_bias","seed"})
            if(body.has(field) && !body.isNull(field))throw new Failure(400,"unsupported_feature","This adapter supports text chat and cleanup only.");
        if(body.has("n") && body.optInt("n",0)!=1)throw new Failure(400,"unsupported_feature","Only one completion is supported.");
        JSONArray source=body.optJSONArray("messages");
        if(source==null || source.length()==0 || source.length()>128)throw new Failure(400,"invalid_messages","Provide bounded text messages.");
        JSONArray messages=new JSONArray();StringBuilder system=new StringBuilder();int bytes=0;
        for(int i=0;i<source.length();i++){
            JSONObject m=source.optJSONObject(i);
            if(m==null || !(m.opt("content") instanceof String))throw new Failure(400,"unsupported_content","Message content must be text.");
            String role=m.optString("role"), text=m.getString("content");
            bytes+=text.getBytes(StandardCharsets.UTF_8).length;
            if(bytes>48*1024)throw new Failure(413,"context_too_large","Split long text into smaller requests.");
            if(role.equals("system")){
                if(messages.length()!=0)throw new Failure(400,"invalid_messages","System instructions must precede conversation messages.");
                if(system.length()>0)system.append('\n');system.append(text);
            } else if(role.equals("user") || role.equals("assistant")) messages.put(new JSONObject().put("role",role).put("content",text));
            else throw new Failure(400,"unsupported_role","Only system, user and assistant roles are supported.");
        }
        if(messages.length()==0 || !messages.getJSONObject(messages.length()-1).getString("role").equals("user"))
            throw new Failure(400,"invalid_messages","The final message must be from the user.");
        Object rawTemperature=body.opt("temperature");
        double temperature=body.optDouble("temperature",0.0);
        if((rawTemperature!=null && !(rawTemperature instanceof Number)) || !Double.isFinite(temperature) || temperature<0 || temperature>2)
            throw new Failure(400,"invalid_temperature","Temperature must be between zero and two.");
        Object rawMax=body.has("max_completion_tokens")?body.opt("max_completion_tokens"):body.opt("max_tokens");
        int max=rawMax==null?1024:rawMax instanceof Number?((Number)rawMax).intValue():0;
        if(max<1 || max>4096 || (rawMax instanceof Number && ((Number)rawMax).doubleValue()!=max))
            throw new Failure(400,"invalid_token_limit","Output limit must be an integer from 1 to 4096.");
        if(body.has("stream") && !(body.opt("stream") instanceof Boolean))throw new Failure(400,"invalid_stream","stream must be true or false.");
        JSONObject nativeBody=new JSONObject().put("messages",messages).put("temperature",temperature).put("max_tokens",max).put("thinking",false);
        if(system.length()>0)nativeBody.put("system",system.toString());
        return new Request(selected,nativeBody,body.optBoolean("stream",false));
    }
    static JSONObject error(Failure failure) {
        try{return new JSONObject().put("error",new JSONObject().put("message",failure.getMessage()).put("type","local_adapter_error").put("code",failure.code));}
        catch(Exception impossible){throw new IllegalStateException(impossible);}
    }
    static JSONObject completion(Request request, JSONObject result) throws Exception {
        if(!request.model.equals(result.optString("model")))throw new Failure(502,"provider_model_changed","The provider changed models; no result was delivered.");
        Object content=result.opt("text");
        if(!(content instanceof String) || ((String)content).isBlank())throw new Failure(502,"empty_result","The provider returned no answer.");
        String finish=result.optInt("decode_tokens",-1)>=request.nativeRequest.getInt("max_tokens")?"length":"stop";
        return base(request,"chat.completion").put("choices",new JSONArray().put(new JSONObject().put("index",0)
                .put("message",new JSONObject().put("role","assistant").put("content",content)).put("finish_reason",finish)));
    }
    static JSONObject chunk(Request request,String text,boolean done)throws Exception{
        return chunk(request,text,done?"stop":null);
    }
    static JSONObject chunk(Request request,String text,String finish)throws Exception{
        return base(request,"chat.completion.chunk").put("choices",new JSONArray().put(new JSONObject().put("index",0)
                .put("delta",finish!=null?new JSONObject():new JSONObject().put("content",text))
                .put("finish_reason",finish==null?JSONObject.NULL:finish)));
    }
    private static JSONObject base(Request request,String type)throws Exception{
        return new JSONObject().put("id",request.id).put("object",type).put("created",request.created).put("model",request.model);
    }
}
