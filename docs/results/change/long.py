import litert_lm,difflib,time,re
e=litert_lm.Engine("g.litertlm",backend=litert_lm.Backend.CPU(),max_num_tokens=4096)
sysm=open("p5.txt").read().strip()
body="""The kitchen: we want to move the sink under the window, because the light is better there and the pipe already passes behind that wall. Marta says the plumber needs two days, and that the old tiles can stay if we are careful.

The floor in the corridor creaks near the bathroom door. Paolo thinks that it's one loose board and that four screws are enough. He can come on a Saturday in February.

For the bathroom we have three quotes:
- Rossi: 4,200 euros, with the tiles included, starts in March
- Bianchi: 3,800 euros, without tiles, starts in April
- Ferri: 5,100 euros, with tiles and a new window, starts in May

Marta prefers Rossi, because she saw the work they did for her sister. I liked Ferri's idea of the window, but it is a lot of money and we would have to ask the building for permission, which takes about sixty days.

The heating: the boiler is from 2009 and the technician says it will last two or three more years. A new one costs around 2,500 euros, half of which comes back with the tax deduction over ten years. We decided to wait.

The electrician found that the line to the oven is too thin. It has to be changed before the sink is moved, because the two walls are opened at the same time. He asked for 350 euros.

Other things: the cellar key is with the neighbour on the second floor, the paint for the living room is called Sand 12, and the skirting boards are ninety centimetres long, not a metre as I had written before."""
body2=body+"\n\n"+body.replace("kitchen","country house kitchen").replace("Marta","Lucia").replace("Paolo","Dario").replace("Rossi","Verdi").replace("Bianchi","Neri").replace("Ferri","Gallo")
for b in (body,body2):
  for ch in ("Rossi's quote is 4,500 euros, not 4,200.","The insurance has to be told before the work starts.","Forget the part about the heating."):
    c=e.create_conversation(system_message=sysm,sampler_config=litert_lm.SamplerConfig(top_k=1,top_p=1.0,temperature=0.0),max_output_tokens=2500)
    t=time.time();a="".join(x.get("text","") for x in c.send_message(f"The note, in English:\nTITLE: House renovation\nCATEGORY: Home\nNOTE:\n{b}\n\nWhat the author says now:\n{ch}")["content"]);c.close()
    n=re.split(r"(?m)^NOTE:\s*",a,maxsplit=1)[-1].strip()
    print("==",len(b),ch,f"{time.time()-t:.0f}s",a.splitlines()[0])
    print("\n".join(l[:260] for l in difflib.unified_diff(b.splitlines(),n.splitlines(),lineterm="",n=0) if not l.startswith(("---","+++","@@"))),flush=True)
