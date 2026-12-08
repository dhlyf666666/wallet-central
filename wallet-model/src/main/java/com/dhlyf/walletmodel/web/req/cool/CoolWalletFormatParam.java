package com.dhlyf.walletmodel.web.req.cool;

import cn.hutool.crypto.asymmetric.KeyType;
import cn.hutool.crypto.asymmetric.RSA;
import cn.hutool.crypto.digest.BCrypt;
import com.alibaba.fastjson2.JSONObject;
import com.alibaba.fastjson2.TypeReference;
import com.dhlyf.walletmodel.base.SpringContextUtil;
import com.dhlyf.walletmodel.common.Chain;
import com.dhlyf.walletmodel.web.req.RequestData;
import lombok.extern.slf4j.Slf4j;

import java.util.Map;
import java.util.TreeMap;

@Slf4j
public class CoolWalletFormatParam {

    //main
    public static void main(String[] args) {

        JSONObject req = new JSONObject();
        req.put("lastId", 1L);
        RequestData requestData = formatParma(req, Chain.TRX);
        System.out.printf("requestData: %s\n", requestData.getDataString());
    }


    public static RequestData formatParma(Object paramObject, Chain chain) {
        Map<String,Object> paramMap = sign(paramObject);
        String paramJson = JSONObject.toJSONString(paramMap);
        //先用自己私钥加密
        String d = prikeyDecryptParam(paramJson);
        //再用finance的公钥加密
        String k = publicEncryptBase64(d);
        RequestData requestData = new RequestData();
        requestData.setDataString(k);
        requestData.setData(null);
        requestData.setChain(chain);
        return requestData;
    }

    public static <T> T parseAndVerify(RequestData<?> requestData,
                                       String coolPrivateKey,
                                       String requestPublicKey,
                                       String signKey,
                                       Class<T> clazz) {
        if (requestData == null || requestData.getDataString() == null) {
            throw new IllegalArgumentException("Empty cold wallet RequestData");
        }
        RSA coolRsa = new RSA(cleanKey(coolPrivateKey), null);
        String innerEncrypted = coolRsa.decryptStr(requestData.getDataString(), KeyType.PrivateKey);

        RSA reqRsa = new RSA(null, cleanKey(requestPublicKey));
        String paramJson = reqRsa.decryptStr(innerEncrypted, KeyType.PublicKey);

        TreeMap<String, String> treeMap = JSONObject.parseObject(paramJson,
                new TypeReference<TreeMap<String, String>>() {
                });
        String providedSign = treeMap.get("sign");
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : treeMap.entrySet()) {
            String key = entry.getKey();
            String val = entry.getValue();
            if (val == null || val.isEmpty() || "sign".equals(key)) {
                continue;
            }
            sb.append(key).append("=").append(val).append("&");
        }
        if (!sb.isEmpty()) {
            sb.deleteCharAt(sb.length() - 1);
        }
        String cleanSignKey = cleanKey(signKey);
        if (providedSign == null || !BCrypt.checkpw(sb.toString() + cleanSignKey, providedSign)) {
            throw new SecurityException("Cold wallet request signature verification failed");
        }
        treeMap.remove("sign");
        return JSONObject.parseObject(JSONObject.toJSONString(treeMap), clazz);
    }

    private static String cleanKey(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        if (trimmed.length() >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            return trimmed.substring(1, trimmed.length() - 1).trim();
        }
        return trimmed;
    }

    /**
     * 用自己的私钥加密
     * @param str
     * @return
     */
    private static String prikeyDecryptParam(String str) {
        String m = cleanKey(SpringContextUtil.getProperty("REQUEST_PRIVATE_KEY"));
        RSA rsa = new RSA(m, null);
        return rsa.encryptBase64(str, KeyType.PrivateKey);
    }

    /**
     * 用冷钱包公钥加密
     * @param str
     * @return
     */
    private static String publicEncryptBase64(String str) {
        String m = cleanKey(SpringContextUtil.getProperty("COOL_PUBLIC_KEY"));
        RSA rsa = new RSA(null, m);
        return rsa.encryptBase64(str, KeyType.PublicKey);
    }

    public static Map<String,Object> sign(Object object) {
        String m = cleanKey(SpringContextUtil.getProperty("REQUEST_MD5_SIGN_KEY"));
        TreeMap<String, String> treeMap = JSONObject.parseObject(JSONObject.toJSONString(object),
                new TypeReference<TreeMap<String, String>>() {
                });
        StringBuilder sb = new StringBuilder();
        for (String key : treeMap.keySet()) {
            //空value key=sing跳过
            if (treeMap.get(key) == null || "".equals(treeMap.get(key)) || "sign".equals(key)) {
                continue;
            }
            sb.append(key).append("=").append(treeMap.get(key)).append("&");
        }
        if (!sb.isEmpty()) {
            sb.deleteCharAt(sb.length() - 1);
        }
        String paramSign = BCrypt.hashpw(sb.toString() + m);
        Map<String,Object> rtn = new TreeMap<>();
        rtn.putAll(treeMap);
        rtn.put("sign",paramSign);
        return rtn;
    }


}
